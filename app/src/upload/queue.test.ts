import type { Photo, UploadStart, UploadStartRequest } from '../api/types';
import {
  canRetry,
  createUploadQueue,
  DECODE_ATTEMPTS,
  isPermanentFailure,
  MAX_RESTARTS,
  MIN_WAKE_SPACING_MS,
  retryDelay,
  throttleDelay,
  type DroppedPhoto,
  type QueueDeps,
  type UploadItem,
} from './queue';
import { droppedText, uploadStatus, uploadStatusText } from './status';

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
  mediaType: 'photo',
  durationMs: null,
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
    // Number of upcoming completions the server refuses because a file differs (400).
    rejectFiles: 0,
    completeError: null as Error | null,
    accessError: null as Error | null,
    // Files that reached storage, by upload address. The fake server completes a photo
    // only when all three of its files are there, like the real one.
    arrived: new Set<string>(),
  };
  const calls = {
    prepare: [] as string[],
    start: [] as string[],
    startAs: [] as string[],
    startBodies: [] as UploadStartRequest[],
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
          thumbByteSize: `${content}.thumb`.length,
          previewByteSize: `${content}.preview`.length,
          thumbMimeType: 'image/jpeg',
          previewMimeType: 'image/jpeg',
          width: 4,
          height: 3,
        };
      },
      async size(key) {
        const content = store.files.get(key);
        if (content === undefined) throw fail(0, 'FILE');
        return content.length;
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
      async checkAccess() {
        if (state.accessError) throw state.accessError;
      },
      async startUpload(_gatheringId, body, userId): Promise<UploadStart> {
        calls.startAs.push(userId);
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
        if (state.completeError) throw state.completeError;
        if (state.rejectFiles > 0) {
          state.rejectFiles -= 1;
          // The server took the photo out, its files with it.
          ['original', 'thumb', 'preview'].forEach((file) => state.arrived.delete(`${photoId}/${file}`));
          throw Object.assign(new Error('올라온 파일이 사진 정보와 달라요.'), { status: 400, code: 'VALIDATION' });
        }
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
  const input = (content: string, extra: { gatheringId?: string; source?: 'camera' | 'picker' } = {}) => ({
    gatheringId: 'g1',
    source: 'camera' as 'camera' | 'picker',
    name: `${content}.heic`,
    blob: new Blob([content]),
    mimeType: 'image/heic' as const,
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
    await queue.enqueue(input('late', { source: 'picker' }));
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
      await queue.enqueue(input('a', { source: 'picker' }));
      await queue.enqueue(input('b', { source: 'picker' }));
      await queue.drain();
      await queue.wake();

      expect(items()).toEqual([]);
      expect(store.files.size).toBe(0);
      expect(calls.start).toEqual(['a', 'b']);
      expect(droppedText(queue.getSnapshot().dropped)).toEqual(['a.heic 외 1장: 행사 방이 알려 준 이유예요.']);
    },
  );

  it('skips a photo the browser cannot open instead of sending a broken thumbnail', async () => {
    const { queue, state, calls, input, advance } = await ready();
    state.undecodable.add('a');
    await queue.enqueue(input('a', { source: 'picker' }));
    await queue.enqueue(input('b'));
    await queue.drain();
    for (let i = 0; i < DECODE_ATTEMPTS; i += 1) await advance(5 * 60_000);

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

// A photo just taken may exist nowhere but here.
describe('camera photos are never deleted by the queue', () => {
  it.each(['GATHERING_CLOSED', 'UPLOAD_PERIOD_OVER', 'ROOM_PHOTO_CAP'])(
    'keeps a refused one (%s) as failed, with its file and the reason',
    async (code) => {
      const { queue, state, calls, input, items, store } = await ready();
      state.startError = Object.assign(new Error('알려 준 이유예요.'), { status: 409, code });
      await queue.enqueue(input('a'));
      await queue.drain();

      expect(items()).toMatchObject([{ status: 'failed', errorCode: code }]);
      expect([...store.files.values()]).toContain('a');
      // Refusals are not retried.
      await queue.retry();
      await queue.wake();
      expect(calls.start).toEqual(['a']);
      expect(items()).toHaveLength(1);
    },
  );

  it('tries a failing decode a few times before giving up, and keeps a camera photo', async () => {
    const { queue, state, calls, input, items, advance, store } = await ready();
    state.undecodable.add('a');
    await queue.enqueue(input('a'));
    await queue.drain();
    for (let i = 0; i < 10; i += 1) await advance(5 * 60_000);

    expect(calls.prepare).toEqual(Array(DECODE_ATTEMPTS).fill('a'));
    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'DECODE' }]);
    expect([...store.files.values()]).toContain('a');
  });

  it('uploads a photo whose first decode failed', async () => {
    const { queue, state, calls, input, items, advance } = await ready();
    state.undecodable.add('a');
    await queue.enqueue(input('a', { source: 'picker' }));
    await queue.drain();
    state.undecodable.clear();
    await advance(retryDelay(1));

    expect(items()).toEqual([]);
    expect(calls.complete).toEqual(['p-a']);
  });
});

describe('uploads that keep failing', () => {
  const MAX_WAIT = 5 * 60_000;

  it('never become failed: they wait, at most a few minutes apart, until they get through', async () => {
    const { queue, state, calls, input, items, advance } = await ready();
    state.putFailures = 30;
    await queue.enqueue(input('a'));
    await queue.drain();
    for (let i = 0; i < 29; i += 1) await advance(MAX_WAIT);

    expect(calls.start).toHaveLength(30);
    expect(items()).toMatchObject([{ status: 'queued', attempts: 30 }]);
    expect(uploadStatus(queue.getSnapshot())).toEqual({ kind: 'retrying', count: 1 });

    await advance(MAX_WAIT);
    expect(items()).toEqual([]);
  });

  it.each([
    [0, 'NETWORK'],
    [503, 'INTERNAL'],
  ])('keep waiting after a %s %s answer', async (status, code) => {
    const { queue, state, input, items, advance } = await ready();
    state.startError = fail(status, code);
    await queue.enqueue(input('a'));
    await queue.drain();
    for (let i = 0; i < 20; i += 1) await advance(MAX_WAIT);

    expect(items()).toMatchObject([{ status: 'queued' }]);
  });

  it('are brought forward by waking, but not more often than the minimum spacing', async () => {
    const { queue, state, calls, input, advance } = await ready();
    state.putFailures = 100;
    await queue.enqueue(input('a'));
    await queue.drain();
    // Several failures in, the next try is well over the spacing away.
    for (let i = 0; i < 6; i += 1) await advance(MAX_WAIT);
    const before = calls.start.length;

    for (let i = 0; i < 20; i += 1) await queue.wake();
    expect(calls.start).toHaveLength(before + 1);

    await advance(MIN_WAKE_SPACING_MS - 1);
    expect(calls.start).toHaveLength(before + 1);
    // The wakes that came too soon are served once, when the spacing has passed.
    await advance(1);
    expect(calls.start).toHaveLength(before + 2);
  });

  it('are tried at once when the page is opened again', async () => {
    const store = memoryStore();
    const first = await ready(store);
    first.state.putFailures = 1;
    await first.queue.enqueue(first.input('a'));
    await first.queue.drain();
    const [stored] = [...store.items.values()];
    store.items.set(stored.id, { ...stored, nextAttemptAt: 1_000_000 });

    const reopened = setup(store);
    await reopened.signIn();
    await reopened.queue.drain();

    expect(reopened.items()).toEqual([]);
  });

  const stoppedEarlier = (errorCode: string, attempts = 8): UploadItem => ({
    id: 'old',
    userId: 'u1',
    gatheringId: 'g1',
    source: 'camera',
    name: 'a.heic',
    mimeType: 'image/heic',
    takenAt: '2026-12-25T10:00:00Z',
    createdAt: 1,
    originalKey: 'o',
    status: 'failed',
    attempts,
    nextAttemptAt: 0,
    errorCode,
  });

  it.each(['NETWORK', 'UPLOAD_PUT', 'UPLOAD_INCOMPLETE', 'INTERNAL', 'UNKNOWN', '502', 'undefined'])(
    'are put back in line when an earlier version had given up on them (%s)',
    async (errorCode) => {
      const store = memoryStore();
      store.items.set('old', stoppedEarlier(errorCode));
      store.files.set('o', 'a');
      const { queue, calls, signIn, items } = setup(store);
      await signIn();
      expect(items()).toMatchObject([{ status: 'queued', attempts: 0 }]);
      await queue.drain();

      expect(calls.complete).toEqual(['p-a']);
      expect(items()).toEqual([]);
    },
  );

  it.each([
    ['FORBIDDEN', 0],
    ['GATHERING_CLOSED', 0],
    ['LOCATION', 0],
    ['REJECTED_FILE', 0],
    ['DECODE', 3],
    ['UNKNOWN', 0],
  ])('leave a refusal (%s) failed when the page is opened again', async (errorCode, attempts) => {
    const store = memoryStore();
    store.items.set('old', stoppedEarlier(errorCode, attempts));
    store.files.set('o', 'a');
    const { queue, calls, signIn, items } = setup(store);
    await signIn();
    await queue.drain();

    expect(calls.start).toEqual([]);
    expect(items()).toMatchObject([{ status: 'failed', errorCode }]);
  });

  it('do not use up the tries of a later decode failure', async () => {
    const { queue, state, input, items, advance, store } = await ready();
    state.startError = fail(503, 'INTERNAL');
    await queue.enqueue(input('a'));
    await queue.drain();
    for (let i = 0; i < 5; i += 1) await advance(MAX_WAIT);
    // The copies are lost and making them again fails once.
    [...store.files.keys()].filter((key) => key.includes('.')).forEach((key) => store.files.delete(key));
    const [stored] = [...store.items.values()];
    store.items.set(stored.id, { ...stored, prepared: undefined });
    state.startError = null;
    state.undecodable.add('a');
    await advance(MAX_WAIT);
    expect(items()).toMatchObject([{ status: 'queued' }]);

    state.undecodable.clear();
    await advance(MAX_WAIT);
    expect(items()).toEqual([]);
  });

  it('do not hide a photo that was refused', async () => {
    const { queue, state, input, advance } = await ready();
    state.startError = fail(403, 'FORBIDDEN');
    await queue.enqueue(input('a'));
    await queue.drain();
    state.startError = fail(503, 'INTERNAL');
    await queue.enqueue(input('b'));
    await queue.drain();
    await advance(MAX_WAIT);

    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ kind: 'failed', count: 1 });
  });

  it('do not count attempts lost because the connection went away', async () => {
    const { queue, state, input, items, advance } = await ready();
    state.putFailures = 100;
    await queue.enqueue(input('a'));
    await queue.drain();
    const before = items()[0].attempts;
    // Every further try happens while the browser reports no connection.
    state.online = false;
    for (let i = 0; i < 8; i += 1) await advance(MAX_WAIT);
    expect(items()[0]).toMatchObject({ status: 'queued', attempts: before });
  });
});

describe('another participant', () => {
  it('leaves an item alone when the session turns out to be someone else’s', async () => {
    const { queue, state, calls, input, items } = await ready();
    state.startError = fail(401, 'OTHER_PARTICIPANT');
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(calls.put).toEqual([]);
    expect(calls.startAs).toEqual(['u1']);
    expect(items()).toMatchObject([{ status: 'queued', attempts: 0 }]);
  });

  it('lists what belongs to someone who is no longer signed in, and can discard it', async () => {
    const { queue, state, input, store } = await ready();
    state.online = false;
    await queue.enqueue(input('a'));

    expect((await queue.stranded('u2')).map((item) => item.name)).toEqual(['a.heic']);
    expect(await queue.stranded(null)).toHaveLength(1);
    expect(await queue.stranded('u1')).toEqual([]);

    const [item] = await queue.stranded('u2');
    await queue.discard(item.id);
    expect(store.items.size + store.files.size).toBe(0);
  });
});

describe('declared sizes and types', () => {
  it('declares all three files at start and sends each with its declared type', async () => {
    const { queue, calls, input } = await ready();
    await queue.enqueue(input('abc'));
    await queue.drain();

    expect(calls.startBodies[0]).toMatchObject({
      byteSize: 3,
      thumbByteSize: 'abc.thumb'.length,
      previewByteSize: 'abc.preview'.length,
      mimeType: 'image/heic',
      thumbMimeType: 'image/jpeg',
      previewMimeType: 'image/jpeg',
    });
  });

  it('declares the same values when an upload is resumed', async () => {
    const { queue, state, calls, input } = await ready();
    state.putFailures = 1;
    await queue.enqueue(input('a'));
    await queue.drain();
    await queue.wake();

    expect(calls.startBodies).toHaveLength(2);
    expect(calls.startBodies[1]).toEqual(calls.startBodies[0]);
    expect(calls.prepare).toEqual(['a']);
  });

  const legacy = (): UploadItem => ({
    id: 'old',
    userId: 'u1',
    gatheringId: 'g1',
    source: 'camera',
    name: 'a.heic',
    mimeType: 'image/heic',
    takenAt: '2026-12-25T10:00:00Z',
    createdAt: 1,
    originalKey: 'o',
    status: 'queued',
    attempts: 0,
    nextAttemptAt: 0,
    prepared: { thumbKey: 't', previewKey: 'p', contentHash: 'a', byteSize: 1, width: 4, height: 3 },
  });

  it('reads missing sizes of an older item from its stored copies', async () => {
    const store = memoryStore();
    store.items.set('old', legacy());
    store.files.set('o', 'a').set('t', 'tt').set('p', 'ppp');
    const { queue, calls, signIn, items } = setup(store);
    await signIn();
    await queue.drain();

    expect(calls.startBodies[0]).toMatchObject({
      thumbByteSize: 2,
      previewByteSize: 3,
      thumbMimeType: 'image/jpeg',
      previewMimeType: 'image/jpeg',
    });
    expect(calls.prepare).toEqual([]);
    expect(items()).toEqual([]);
  });

  it('makes the copies of an older item again when one is gone', async () => {
    const store = memoryStore();
    store.items.set('old', legacy());
    store.files.set('o', 'a').set('t', 'tt');
    const { queue, calls, signIn, items } = setup(store);
    await signIn();
    await queue.drain();

    expect(calls.prepare).toEqual(['a']);
    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
  });

  it('does not send an original over the maximum', async () => {
    const store = memoryStore();
    const item = legacy();
    store.items.set('old', { ...item, prepared: { ...item.prepared!, byteSize: 52_428_801 } });
    store.files.set('o', 'a').set('t', 'tt').set('p', 'ppp');
    const { queue, calls, signIn, items } = setup(store);
    await signIn();
    await queue.drain();

    expect(calls.start).toEqual([]);
    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'SIZE' }]);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ message: '50MB가 넘는 사진은 올릴 수 없어요.' });
  });
});

describe('the server refuses the stored files (400 on complete)', () => {
  it('starts the photo again from scratch and finishes', async () => {
    const { queue, state, calls, input, items, advance, store } = await ready();
    state.rejectFiles = 1;
    await queue.enqueue(input('a'));
    await queue.drain();
    expect(items()).toMatchObject([{ status: 'queued', restarts: 1 }]);
    expect(items()[0].photoId).toBeUndefined();
    // The old copies are gone; only the original waits.
    expect([...store.files.values()]).toEqual(['a']);

    await advance(retryDelay(1));
    expect(calls.prepare).toEqual(['a', 'a']);
    expect(calls.start).toEqual(['a', 'a']);
    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
  });

  it.each(['camera', 'picker'] as const)('gives up after a few restarts and keeps the %s photo as failed', async (source) => {
    const { queue, state, calls, input, items, advance, store } = await ready();
    state.rejectFiles = 100;
    await queue.enqueue(input('a', { source }));
    await queue.drain();
    for (let i = 0; i < 6; i += 1) await advance(5 * 60_000);

    expect(calls.start).toHaveLength(MAX_RESTARTS + 1);
    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'REJECTED_FILE' }]);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ message: '올라온 파일이 사진 정보와 달라요.' });
    expect([...store.files.values()]).toEqual(['a']);

    // "다시" starts over with a fresh allowance.
    state.rejectFiles = 0;
    await queue.retry();
    await queue.drain();
    expect(items()).toEqual([]);
  });
});

describe('too many unfinished uploads (429)', () => {
  it('waits longer each time without failing anything, and starts nothing else meanwhile', async () => {
    const { queue, state, calls, input, items, advance } = await ready();
    state.startError = fail(429, 'RATE_LIMITED');
    await queue.enqueue(input('a'));
    await queue.enqueue(input('b'));
    await queue.drain();

    expect(calls.start).toEqual(['a']);
    expect(uploadStatus(queue.getSnapshot())).toEqual({ kind: 'waiting', count: 2 });
    expect(uploadStatusText(uploadStatus(queue.getSnapshot()))).toContain('잠시 뒤에');

    await advance(throttleDelay(1) - 1);
    expect(calls.start).toHaveLength(1);
    for (let i = 0; i < 16; i += 1) await advance(throttleDelay(100));
    expect(items().map((item) => [item.status, item.attempts])).toEqual([
      ['queued', 0],
      ['queued', 0],
    ]);
    expect(throttleDelay(2)).toBeGreaterThan(throttleDelay(1));

    state.startError = null;
    await advance(throttleDelay(100));
    expect(items()).toEqual([]);
  });
});

describe('the upload period is over (409 on complete)', () => {
  const closed = () => Object.assign(new Error('올릴 수 있는 기간이 끝났어요.'), { status: 409, code: 'GATHERING_CLOSED' });

  it('keeps a camera photo with the server’s sentence and does not try again', async () => {
    const { queue, state, calls, input, items, store } = await ready();
    state.completeError = closed();
    await queue.enqueue(input('a'));
    await queue.drain();
    await queue.retry();
    await queue.wake();

    expect(calls.complete).toHaveLength(1);
    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'GATHERING_CLOSED' }]);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ message: '올릴 수 있는 기간이 끝났어요.' });
    expect([...store.files.values()]).toContain('a');
  });

  it('drops a chosen photo, naming it with the server’s sentence', async () => {
    const { queue, state, input, items } = await ready();
    state.completeError = closed();
    await queue.enqueue(input('a', { source: 'picker' }));
    await queue.drain();

    expect(items()).toEqual([]);
    expect(droppedText(queue.getSnapshot().dropped)).toEqual(['a.heic: 올릴 수 있는 기간이 끝났어요.']);
  });
});

describe('a participant who is no longer in the room', () => {
  it('keeps a camera photo for saving and never tries it again', async () => {
    const { queue, state, calls, input, advance, items } = await ready();
    state.startError = fail(403, 'FORBIDDEN');
    await queue.enqueue(input('a'));
    await queue.drain();
    await advance(10 * 60_000);
    await queue.retry();
    await queue.drain();

    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'FORBIDDEN' }]);
    expect(calls.start).toEqual(['a']);
    expect(canRetry(items()[0])).toBe(false);
    expect(uploadStatusText(uploadStatus(queue.getSnapshot()))).toBe('1장: 이 방의 멤버가 아니어서 올리지 못했어요.');
  });

  it('drops a chosen photo and says why', async () => {
    const { queue, state, input, store, items } = await ready();
    state.startError = fail(403, 'FORBIDDEN');
    await queue.enqueue(input('a', { source: 'picker' }));
    await queue.drain();

    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
    expect(droppedText(queue.getSnapshot().dropped)).toEqual(['a.heic: 이 방의 멤버가 아니어서 올리지 못했어요']);
  });

  it('stops an upload whose row went away with the participant', async () => {
    const { queue, state, input, items } = await ready();
    state.completeError = fail(404, 'NOT_FOUND');
    state.accessError = fail(403, 'FORBIDDEN');
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'FORBIDDEN' }]);
  });

  it.each(['camera', 'picker'] as const)('quietly drops a %s photo that was removed from the room', async (source) => {
    const { queue, state, calls, input, store, items } = await ready();
    state.putFailures = 1;
    await queue.enqueue(input('a', { source }));
    await queue.drain();
    state.completeError = fail(410, 'PHOTO_REMOVED');
    await queue.wake();

    expect(items()).toEqual([]);
    expect(queue.getSnapshot().dropped).toEqual([]);
    expect(store.items.size + store.files.size).toBe(0);
    // Not started over.
    expect(calls.start).toEqual(['a']);
  });

  it('leaves a photo that alone went away as it was', async () => {
    const { queue, state, input, items } = await ready();
    state.completeError = fail(404, 'NOT_FOUND');
    await queue.enqueue(input('a'));
    await queue.drain();

    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'NOT_FOUND' }]);
  });
});

describe('a room its creator deleted', () => {
  const deleted = () => fail(410, 'ROOM_DELETED');

  it('refuses a chosen photo for good, drops it and says why', async () => {
    const { queue, state, calls, input, items, store } = await ready();
    state.startError = deleted();
    await queue.enqueue(input('a', { source: 'picker' }));
    await queue.drain();

    expect(isPermanentFailure(deleted())).toBe(true);
    expect(calls.start).toHaveLength(1);
    expect(items()).toEqual([]);
    expect(store.files.size).toBe(0);
    expect(droppedText(queue.getSnapshot().dropped)).toEqual(['a.heic: 방이 지워져서 올리지 못했어요']);
  });

  // It may exist nowhere else: kept for saving, never sent again.
  it('keeps a photo just taken, not to be tried again', async () => {
    const { queue, state, calls, input, items } = await ready();
    state.startError = deleted();
    await queue.enqueue(input('a'));
    await queue.drain();
    await queue.retry();
    await queue.drain();

    expect(calls.start).toHaveLength(1);
    expect(items()).toMatchObject([{ status: 'failed', errorCode: 'ROOM_DELETED' }]);
    expect(canRetry(items()[0])).toBe(false);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ message: '방이 지워져서 올리지 못했어요.' });
  });

  it('is forgotten with its files when the user deleted it, other rooms untouched', async () => {
    const { queue, state, input, items, store } = await ready();
    state.online = false;
    await queue.enqueue(input('a'));
    await queue.enqueue(input('b', { gatheringId: 'g2' }));
    store.dropped.set('x', { id: 'x', userId: 'u1', gatheringId: 'g1', name: 'x.heic', reason: 'window' });

    await queue.dropGatherings(new Set(['g1']));

    expect(items().map((item) => item.gatheringId)).toEqual(['g2']);
    expect([...store.files.values()]).toEqual(['b']);
    expect(store.dropped.size).toBe(0);
  });
});
