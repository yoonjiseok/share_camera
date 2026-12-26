import type { Photo, UploadStart } from '../api/types';
import {
  createUploadQueue,
  isPermanentFailure,
  retryDelay,
  type DroppedPhoto,
  type QueueDeps,
  type UploadItem,
} from './queue';
import { droppedText, uploadStatus } from './status';

const photo = (id: string): Photo => ({
  id,
  gatheringId: 'g1',
  uploaderId: 'u1',
  status: 'pending',
  source: 'camera',
  width: 4,
  height: 3,
  takenAt: '2026-12-25T10:00:00Z',
  uploadedAt: null,
  locked: false,
  lockExpiresAt: null,
  heartCount: 0,
  hearted: false,
  mine: true,
  thumbUrl: null,
  previewUrl: null,
});

const fail = (status: number, code: string) => Object.assign(new Error(code), { status, code });

// What survives a reload: the queue records and the files.
function memoryStore() {
  return { items: new Map<string, UploadItem>(), dropped: new Map<string, DroppedPhoto>(), files: new Map<string, string>() };
}

// A queue wired to fakes, with a clock and timers the test moves by hand. A second setup
// on the same store is the page opened again.
function setup(store = memoryStore()) {
  let clock = 1_000;
  let nextId = store.items.size;
  const timers: { run: () => void; at: number }[] = [];
  const state = {
    online: true,
    quota: false,
    // Photos (by content) this browser cannot decode.
    undecodable: new Set<string>(),
    // Hashes the server already has: start answers with uploads: null.
    onServer: new Set<string>(),
    // Number of upcoming upload rounds in which every file transfer fails.
    putFailures: 0,
    roundFails: false,
    startError: null as Error | null,
    // Files that reached storage, by upload address. The fake server completes a photo
    // only when all three of its files are there, like the real one.
    arrived: new Set<string>(),
  };
  const calls = {
    prepare: [] as string[],
    start: [] as string[],
    startBodies: [] as { source: string; takenAt: string }[],
    put: [] as { url: string; content: string; contentType: string }[],
    complete: [] as string[],
    uploaded: [] as boolean[],
    locks: 0,
  };
  let fileId = 0;

  const deps: QueueDeps = {
    storage: {
      load: async () => structuredClone({ items: [...store.items.values()], dropped: [...store.dropped.values()] }),
      addItem: async (item) => void store.items.set(item.id, structuredClone(item)),
      async updateItem(id, changes) {
        const current = store.items.get(id);
        if (!current) return undefined;
        store.items.set(id, { ...current, ...changes });
        return structuredClone(store.items.get(id));
      },
      removeItem: async (id) => void store.items.delete(id),
      addDropped: async (entry) => void store.dropped.set(entry.id, entry),
      removeDropped: async (id) => void store.dropped.delete(id),
    },
    files: {
      async add(blob) {
        if (state.quota) throw fail(0, 'QUOTA');
        const key = `file-${store.files.size}-${(fileId += 1)}`;
        store.files.set(key, await blob.text());
        return key;
      },
      // The "content" of a file is its text, which also serves as its hash.
      async prepare(item) {
        const content = store.files.get(item.originalKey) as string;
        calls.prepare.push(content);
        if (state.undecodable.has(content)) throw fail(0, 'DECODE');
        store.files.set(`${item.originalKey}.thumb`, `${content}.thumb`);
        store.files.set(`${item.originalKey}.preview`, `${content}.preview`);
        return {
          thumbKey: `${item.originalKey}.thumb`,
          previewKey: `${item.originalKey}.preview`,
          contentHash: content,
          byteSize: content.length,
          width: 4,
          height: 3,
        };
      },
      async put(url, key, contentType) {
        calls.put.push({ url, content: store.files.get(key) as string, contentType });
        if (state.roundFails) throw fail(0, 'UPLOAD_PUT');
        state.arrived.add(url);
      },
      async remove(keys) {
        keys.forEach((key) => store.files.delete(key));
      },
    },
    api: {
      async startUpload(_gatheringId, body): Promise<UploadStart> {
        calls.start.push(body.contentHash);
        calls.startBodies.push(body);
        if (state.startError) throw state.startError;
        state.roundFails = state.putFailures > 0;
        if (state.roundFails) state.putFailures -= 1;
        const id = `p-${body.contentHash}`;
        if (state.onServer.has(body.contentHash)) return { photo: photo(id), uploads: null };
        return {
          photo: photo(id),
          uploads: { originalUrl: `${id}/original`, thumbUrl: `${id}/thumb`, previewUrl: `${id}/preview` },
        };
      },
      async completeUpload(photoId) {
        calls.complete.push(photoId);
        const all = ['original', 'thumb', 'preview'].every((file) => state.arrived.has(`${photoId}/${file}`));
        if (!all) throw fail(409, 'UPLOAD_INCOMPLETE');
        return photo(photoId);
      },
    },
    network: { online: () => state.online },
    lock: async (task) => {
      calls.locks += 1;
      await task();
    },
    newId: () => `item-${String((nextId += 1)).padStart(3, '0')}`,
    now: () => clock,
    setTimer: (run, ms) => {
      const timer = { run, at: clock + ms };
      timers.push(timer);
      return () => {
        const index = timers.indexOf(timer);
        if (index >= 0) timers.splice(index, 1);
      };
    },
    onUploaded: (_gatheringId, added) => void calls.uploaded.push(added),
  };

  const queue = createUploadQueue(deps);
  const input = (content: string, extra: { gatheringId?: string } = {}) => ({
    gatheringId: 'g1',
    source: 'camera' as const,
    name: `${content}.heic`,
    blob: new Blob([content]),
    mimeType: 'image/heic',
    takenAt: '2026-12-25T10:00:00Z',
    ...extra,
  });
  // Moves the clock forward and runs the timers that came due.
  async function advance(ms: number) {
    clock += ms;
    for (const timer of timers.filter((candidate) => candidate.at <= clock)) {
      timers.splice(timers.indexOf(timer), 1);
      timer.run();
    }
    await queue.drain();
  }
  const signIn = () => queue.setOwner('u1');
  const items = () => queue.getSnapshot().items;
  return { queue, state, calls, input, advance, store, signIn, items };
}

async function ready(store?: ReturnType<typeof memoryStore>) {
  const context = setup(store);
  await context.signIn();
  return context;
}

describe('upload queue', () => {
  it('moves waiting photos to the participant a guest was merged into', async () => {
    const { queue, state, input, items } = await ready();
    state.online = false;
    await queue.enqueue(input('a'));
    await queue.setOwner('u2');
    expect(items()).toEqual([]);

    await queue.reassign('u1', 'u2');

    expect(items().map((item) => item.userId)).toEqual(['u2']);
  });

  it('uploads the original unchanged with both copies, completes, and deletes its files', async () => {
    const { queue, calls, input, store, items } = await ready();
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(calls.put).toEqual([
      { url: 'p-a/original', content: 'a', contentType: 'image/heic' },
      { url: 'p-a/thumb', content: 'a.thumb', contentType: 'image/jpeg' },
      { url: 'p-a/preview', content: 'a.preview', contentType: 'image/jpeg' },
    ]);
    expect(calls.complete).toEqual(['p-a']);
    expect(calls.uploaded).toEqual([true]);
    expect(items()).toEqual([]);
    expect(store.items.size + store.files.size).toBe(0);
  });

  it('is stored with its file before any network call', async () => {
    const { queue, state, input, store, calls } = await ready();
    state.online = false;
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(store.items.size).toBe(1);
    expect([...store.files.values()]).toEqual(['a']);
    expect(calls.start).toEqual([]);
    expect(queue.getSnapshot().paused).toBe('offline');
    expect(uploadStatus(queue.getSnapshot())).toEqual({ kind: 'offline', count: 1 });
  });

  it('goes on by itself when the connection is back', async () => {
    const { queue, state, calls, input, items } = await ready();
    state.online = false;
    await queue.enqueue(input('a'));
    await queue.drain();
    state.online = true;
    await queue.wake();

    expect(calls.complete).toEqual(['p-a']);
    expect(items()).toEqual([]);
    expect(queue.getSnapshot().paused).toBeNull();
  });

  it('retries a failed transfer with a growing delay', async () => {
    const { queue, state, calls, input, advance, items } = await ready();
    state.putFailures = 2;
    await queue.enqueue(input('a'));
    await queue.drain();
    expect(items()[0]).toMatchObject({ status: 'queued', attempts: 1 });

    // Not due yet: nothing happens.
    await advance(retryDelay(1) - 1);
    expect(calls.start).toHaveLength(1);

    await advance(1);
    expect(items()[0]).toMatchObject({ status: 'queued', attempts: 2 });
    expect(retryDelay(2)).toBeGreaterThan(retryDelay(1));

    await advance(retryDelay(2));
    expect(items()).toEqual([]);
    expect(calls.uploaded).toEqual([true]);
    // The copies and the hash were made once, not once per attempt.
    expect(calls.prepare).toEqual(['a']);
  });

  it('does not wait out the delay when the page or the network comes back', async () => {
    const { queue, state, input, items } = await ready();
    state.putFailures = 1;
    await queue.enqueue(input('a'));
    await queue.drain();
    await queue.wake();
    expect(items()).toEqual([]);
  });

  it('caps the retry delay', () => {
    expect(retryDelay(1)).toBe(2_000);
    expect(retryDelay(50)).toBe(5 * 60_000);
  });

  it('retries network and server errors but stops on errors that cannot succeed', () => {
    expect(isPermanentFailure(fail(0, 'NETWORK'))).toBe(false);
    expect(isPermanentFailure(fail(500, 'INTERNAL'))).toBe(false);
    expect(isPermanentFailure(fail(401, 'UNAUTHORIZED'))).toBe(false);
    expect(isPermanentFailure(fail(429, 'TOO_MANY'))).toBe(false);
    expect(isPermanentFailure(fail(409, 'UPLOAD_INCOMPLETE'))).toBe(false);
    expect(isPermanentFailure(fail(403, 'FORBIDDEN'))).toBe(true);
    expect(isPermanentFailure(fail(0, 'QUOTA'))).toBe(true);
  });

  it('keeps a permanently failed photo for the user and does not block the ones behind it', async () => {
    const { queue, state, calls, input, items, store } = await ready();
    state.startError = fail(403, 'FORBIDDEN');
    await queue.enqueue(input('a'));
    await queue.drain();
    state.startError = null;
    await queue.enqueue(input('b'));
    await queue.drain();

    expect(items()).toHaveLength(1);
    expect(items()[0]).toMatchObject({ name: 'a.heic', status: 'failed', errorCode: 'FORBIDDEN' });
    expect(calls.complete).toEqual(['p-b']);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ kind: 'failed', count: 1 });

    await queue.discard(items()[0].id);
    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
  });

  it('drops a photo whose upload window is over and says which', async () => {
    const { queue, state, input, items, store } = await ready();
    state.startError = fail(409, 'GATHERING_CLOSED');
    await queue.enqueue(input('late'));
    await queue.drain();

    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
    const { dropped } = queue.getSnapshot();
    expect(droppedText(dropped)).toEqual(['late.heic: 올릴 수 있는 기간이 지나 올리지 못했어요']);

    await queue.dismissDropped(dropped.map((entry) => entry.id));
    expect(queue.getSnapshot().dropped).toEqual([]);
  });

  it.each(['UPLOAD_NOT_OPEN_YET', 'UPLOAD_PERIOD_OVER', 'ROOM_PHOTO_CAP', 'UPLOADER_PHOTO_CAP'])(
    'drops a photo an event room refuses (%s), with the server’s sentence, and does not try again',
    async (code) => {
      const { queue, state, calls, input, items, store } = await ready();
      state.startError = Object.assign(new Error('행사 방이 알려 준 이유예요.'), { status: 409, code });
      await queue.enqueue(input('a'));
      await queue.enqueue(input('b'));
      await queue.drain();
      await queue.wake();

      expect(items()).toEqual([]);
      expect(store.files.size).toBe(0);
      expect(calls.start).toEqual(['a', 'b']);
      expect(droppedText(queue.getSnapshot().dropped)).toEqual(['a.heic 외 1장: 행사 방이 알려 준 이유예요.']);
    },
  );

  it('skips a photo the browser cannot open instead of sending a broken thumbnail', async () => {
    const { queue, state, calls, input } = await ready();
    state.undecodable.add('a');
    await queue.enqueue(input('a'));
    await queue.enqueue(input('b'));
    await queue.drain();

    expect(calls.start).toEqual(['b']);
    expect(queue.getSnapshot().dropped).toMatchObject([{ name: 'a.heic', reason: 'decode' }]);
  });

  it('tells the caller when there is no room to keep the photo', async () => {
    const { queue, state, input, items, store } = await ready();
    state.quota = true;
    await expect(queue.enqueue(input('a'))).rejects.toMatchObject({ code: 'QUOTA' });
    expect(items()).toEqual([]);
    expect(store.items.size).toBe(0);
  });

  it('resumes after a reload: a stored item that was mid-upload is sent again', async () => {
    const store = memoryStore();
    const first = await ready(store);
    first.state.online = false;
    await first.queue.enqueue(first.input('a'));
    await first.queue.drain();
    const [stored] = [...store.items.values()];
    store.items.set(stored.id, { ...stored, status: 'uploading' });

    const reopened = setup(store);
    await reopened.signIn();
    // What is left is shown before anything is sent.
    expect(reopened.items()).toHaveLength(1);
    await reopened.queue.drain();

    expect(reopened.calls.complete).toEqual(['p-a']);
    expect(reopened.items()).toEqual([]);
  });

  it('resumes after a reload: files that already arrived are only completed', async () => {
    const store = memoryStore();
    store.items.set('old', {
      id: 'old',
      userId: 'u1',
      gatheringId: 'g1',
      source: 'camera',
      name: 'a.heic',
      mimeType: 'image/heic',
      takenAt: '2026-12-25T10:00:00Z',
      createdAt: 1,
      originalKey: 'o',
      status: 'uploading',
      attempts: 0,
      nextAttemptAt: 0,
      photoId: 'p-a',
      prepared: { thumbKey: 't', previewKey: 'p', contentHash: 'a', byteSize: 1, width: 4, height: 3 },
    });
    const { queue, state, calls, signIn, items } = setup(store);
    ['original', 'thumb', 'preview'].forEach((file) => state.arrived.add(`p-a/${file}`));
    await signIn();
    await queue.drain();

    expect(calls.complete).toEqual(['p-a']);
    expect(calls.start).toEqual([]);
    expect(calls.put).toEqual([]);
    expect(items()).toEqual([]);
  });

  it('asks for new upload addresses when the files did not arrive, and never stores them', async () => {
    const { queue, state, calls, input, store, items } = await ready();
    state.putFailures = 1;
    await queue.enqueue(input('a'));
    await queue.drain();
    expect(JSON.stringify([...store.items.values()])).not.toContain('/original');

    await queue.wake();
    // complete was refused (UPLOAD_INCOMPLETE), so the upload started over.
    expect(calls.complete).toEqual(['p-a', 'p-a']);
    expect(calls.start).toEqual(['a', 'a']);
    expect(items()).toEqual([]);
  });

  it('treats a photo the server already has as done', async () => {
    const { queue, state, calls, input, items } = await ready();
    state.onServer.add('a');
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(calls.put).toEqual([]);
    expect(calls.complete).toEqual([]);
    expect(calls.uploaded).toEqual([false]);
    expect(items()).toEqual([]);
  });

  it('sends a quick burst one photo at a time, in order, under the lock', async () => {
    const { queue, calls, input, items } = await ready();
    const names = ['1', '2', '3', '4', '5'];
    for (const name of names) await queue.enqueue(input(name));
    await queue.drain();

    expect(calls.start).toEqual(names);
    expect(calls.complete).toEqual(names.map((name) => `p-${name}`));
    expect(calls.put.map((put) => put.url.split('/')[0])).toEqual(names.flatMap((name) => Array(3).fill(`p-${name}`)));
    expect(calls.locks).toBeGreaterThan(0);
    expect(items()).toEqual([]);
  });

  it('keeps a camera photo going after the gathering ended, sending source and time unchanged', async () => {
    const { queue, state, calls, input } = await ready();
    state.online = false;
    await queue.enqueue(input('late'));
    state.online = true;
    await queue.wake();
    expect(calls.startBodies.at(-1)).toMatchObject({ source: 'camera', takenAt: '2026-12-25T10:00:00Z' });
  });

  it('sends a photo once when the same content is queued twice', async () => {
    const { queue, state, calls, input, items } = await ready();
    state.putFailures = 1;
    await queue.enqueue(input('same'));
    await queue.enqueue(input('same'));
    await queue.drain();
    expect(items()).toHaveLength(1);
    await queue.wake();

    expect(items()).toEqual([]);
    expect(calls.start).toEqual(['same', 'same']);
    expect(calls.uploaded).toEqual([false, true]);
  });

  it('never sends one user’s photos under another login, and clear() drops only one’s own', async () => {
    const { queue, state, calls, input, store, items } = await ready();
    state.online = false;
    await queue.enqueue(input('mine'));
    await queue.setOwner('u2');
    state.online = true;
    await queue.drain();
    expect(items()).toEqual([]);
    expect(calls.start).toEqual([]);

    await queue.clear();
    expect(store.items.size).toBe(1);

    await queue.setOwner('u1');
    await queue.clear();
    expect(store.items.size + store.files.size).toBe(0);
  });

  it('sends nothing while nobody is signed in', async () => {
    const { queue, input, calls } = setup();
    await expect(queue.enqueue(input('a'))).rejects.toThrow();
    await queue.drain();
    expect(calls.start).toEqual([]);
  });
});
