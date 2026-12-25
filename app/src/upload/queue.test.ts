import type { Photo, UploadStart } from '../api/types';
import { createUploadQueue, isPermanentFailure, retryDelay, type QueueDeps, type UploadItem } from './queue';
import { uploadStatus } from './status';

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

// A queue wired to in-memory fakes, with a clock and timers the test moves by hand.
function setup(stored: UploadItem[] = []) {
  let saved: UploadItem[] = stored;
  let clock = 1_000;
  let nextId = 0;
  const timers: { run: () => void; at: number }[] = [];
  const state = {
    online: true,
    cellular: false,
    allowCellular: true,
    // Hash per original file; defaults to the file name, so each file is a different photo.
    hashes: {} as Record<string, string>,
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
    put: [] as { url: string; uri: string; contentType: string }[],
    complete: [] as string[],
    removed: [] as string[],
    uploaded: [] as string[],
    // Of those, the ones that put a new photo in the room.
    added: [] as boolean[],
  };

  const deps: QueueDeps = {
    storage: {
      load: async () => saved,
      save: async (items) => {
        saved = JSON.parse(JSON.stringify(items)) as UploadItem[];
      },
    },
    files: {
      async prepare(item) {
        calls.prepare.push(item.originalUri);
        return {
          thumbUri: `${item.originalUri}.thumb`,
          previewUri: `${item.originalUri}.preview`,
          contentHash: state.hashes[item.originalUri] ?? item.originalUri,
          byteSize: 100,
          width: 4,
          height: 3,
        };
      },
      async put(url, uri, contentType) {
        calls.put.push({ url, uri, contentType });
        if (state.roundFails) throw fail(0, 'UPLOAD_PUT');
        state.arrived.add(url);
      },
      async remove(uris) {
        calls.removed.push(...uris);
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
    network: { get: async () => ({ online: state.online, cellular: state.cellular }) },
    allowCellular: async () => state.allowCellular,
    newId: () => `item-${(nextId += 1)}`,
    now: () => clock,
    setTimer: (run, ms) => {
      const timer = { run, at: clock + ms };
      timers.push(timer);
      return () => {
        const index = timers.indexOf(timer);
        if (index >= 0) timers.splice(index, 1);
      };
    },
    onUploaded: (gatheringId, added) => {
      calls.uploaded.push(gatheringId);
      calls.added.push(added);
    },
  };

  const queue = createUploadQueue(deps);
  const input = (uri: string) => ({
    gatheringId: 'g1',
    source: 'camera' as const,
    originalUri: uri,
    mimeType: 'image/heic',
    takenAt: '2026-12-25T10:00:00Z',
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
  return { queue, state, calls, input, advance, saved: () => saved, timers };
}

describe('upload queue', () => {
  it('uploads the untouched original and both copies, then completes and cleans up', async () => {
    const { queue, calls, input, saved } = setup();
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(calls.put).toEqual([
      { url: 'p-a.heic/original', uri: 'a.heic', contentType: 'image/heic' },
      { url: 'p-a.heic/thumb', uri: 'a.heic.thumb', contentType: 'image/jpeg' },
      { url: 'p-a.heic/preview', uri: 'a.heic.preview', contentType: 'image/jpeg' },
    ]);
    expect(calls.complete).toEqual(['p-a.heic']);
    expect(calls.removed).toEqual(['a.heic', 'a.heic.thumb', 'a.heic.preview']);
    expect(calls.uploaded).toEqual(['g1']);
    expect(queue.getSnapshot().items).toEqual([]);
    expect(saved()).toEqual([]);
  });

  it('is persisted the moment a photo is queued, before any network call', async () => {
    const { queue, state, input, saved, calls } = setup();
    state.online = false;
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(saved()).toHaveLength(1);
    expect(calls.start).toEqual([]);
    expect(queue.getSnapshot().paused).toBe('offline');
  });

  it('retries a failed transfer with a growing delay', async () => {
    const { queue, state, calls, input, advance } = setup();
    state.putFailures = 2;
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    let [item] = queue.getSnapshot().items;
    expect(item).toMatchObject({ status: 'queued', attempts: 1 });
    expect(queue.getSnapshot().items).toHaveLength(1);

    // Not due yet: nothing happens.
    await advance(retryDelay(1) - 1);
    expect(calls.start).toHaveLength(1);

    // Second attempt fails too, and waits longer.
    await advance(1);
    [item] = queue.getSnapshot().items;
    expect(item).toMatchObject({ status: 'queued', attempts: 2 });
    expect(retryDelay(2)).toBeGreaterThan(retryDelay(1));

    await advance(retryDelay(2));
    expect(queue.getSnapshot().items).toEqual([]);
    expect(calls.uploaded).toEqual(['g1']);
    // The copies and the hash were made once, not once per attempt.
    expect(calls.prepare).toEqual(['a.heic']);
  });

  it('caps the retry delay', () => {
    expect(retryDelay(1)).toBe(2_000);
    expect(retryDelay(50)).toBe(5 * 60_000);
  });

  it('retries network and server errors but stops on errors that cannot succeed', () => {
    expect(isPermanentFailure(fail(0, 'NETWORK'))).toBe(false);
    expect(isPermanentFailure(fail(500, 'INTERNAL'))).toBe(false);
    expect(isPermanentFailure(fail(401, 'UNAUTHORIZED'))).toBe(false);
    expect(isPermanentFailure(fail(409, 'UPLOAD_INCOMPLETE'))).toBe(false);
    expect(isPermanentFailure(fail(409, 'GATHERING_CLOSED'))).toBe(true);
    expect(isPermanentFailure(fail(403, 'FORBIDDEN'))).toBe(true);
    expect(isPermanentFailure(fail(0, 'LOCATION'))).toBe(true);
  });

  it('keeps a permanently failed photo for the user and does not block the ones behind it', async () => {
    const { queue, state, calls, input } = setup();
    state.startError = fail(409, 'GATHERING_CLOSED');
    await queue.enqueue(input('a.heic'));
    await queue.drain();
    state.startError = null;
    await queue.enqueue(input('b.heic'));
    await queue.drain();

    const { items } = queue.getSnapshot();
    expect(items).toHaveLength(1);
    expect(items[0]).toMatchObject({ originalUri: 'a.heic', status: 'failed', errorCode: 'GATHERING_CLOSED' });
    expect(calls.complete).toEqual(['p-b.heic']);
    expect(uploadStatus(queue.getSnapshot())).toMatchObject({ kind: 'failed', count: 1 });

    // The user can drop it; its files are deleted.
    await queue.discard(items[0].id);
    expect(queue.getSnapshot().items).toEqual([]);
    expect(calls.removed).toContain('a.heic');
  });

  it('resumes after a restart: a stored item that was mid-upload is sent again', async () => {
    const stored: UploadItem = {
      id: 'old',
      gatheringId: 'g1',
      source: 'camera',
      originalUri: 'a.heic',
      mimeType: 'image/heic',
      takenAt: '2026-12-25T10:00:00Z',
      status: 'uploading',
      attempts: 0,
      nextAttemptAt: 0,
    };
    const { queue, calls } = setup([stored]);
    await queue.drain();

    expect(calls.put).toHaveLength(3);
    expect(calls.complete).toEqual(['p-a.heic']);
    expect(queue.getSnapshot().items).toEqual([]);
  });

  it('resumes after a restart: files that already arrived are only completed', async () => {
    const stored: UploadItem = {
      id: 'old',
      gatheringId: 'g1',
      source: 'camera',
      originalUri: 'a.heic',
      mimeType: 'image/heic',
      takenAt: '2026-12-25T10:00:00Z',
      status: 'uploading',
      attempts: 0,
      nextAttemptAt: 0,
      photoId: 'p-a.heic',
      prepared: { thumbUri: 't', previewUri: 'p', contentHash: 'a.heic', byteSize: 1, width: 4, height: 3 },
    };
    const { queue, state, calls } = setup([stored]);
    ['original', 'thumb', 'preview'].forEach((file) => state.arrived.add(`p-a.heic/${file}`));
    await queue.drain();

    expect(calls.complete).toEqual(['p-a.heic']);
    expect(calls.start).toEqual([]);
    expect(calls.put).toEqual([]);
    expect(queue.getSnapshot().items).toEqual([]);
  });

  it('resumes after a restart: asks for new upload addresses when the files did not arrive', async () => {
    const stored: UploadItem = {
      id: 'old',
      gatheringId: 'g1',
      source: 'camera',
      originalUri: 'a.heic',
      mimeType: 'image/heic',
      takenAt: '2026-12-25T10:00:00Z',
      status: 'queued',
      attempts: 0,
      nextAttemptAt: 0,
      photoId: 'p-a.heic',
      prepared: { thumbUri: 't', previewUri: 'p', contentHash: 'a.heic', byteSize: 1, width: 4, height: 3 },
    };
    const { queue, calls } = setup([stored]);
    await queue.drain();

    // complete was refused (UPLOAD_INCOMPLETE), so the upload started over.
    expect(calls.complete).toEqual(['p-a.heic', 'p-a.heic']);
    expect(calls.start).toEqual(['a.heic']);
    expect(calls.put).toHaveLength(3);
    expect(queue.getSnapshot().items).toEqual([]);
  });

  it('never stores upload addresses', async () => {
    const { queue, state, input, saved } = setup();
    state.putFailures = 1;
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(saved()).toHaveLength(1);
    expect(JSON.stringify(saved())).not.toContain('/original');
  });

  it('skips the transfer when the server already has the photo (same hash)', async () => {
    const { queue, state, calls, input } = setup();
    state.onServer.add('a.heic');
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(calls.start).toEqual(['a.heic']);
    expect(calls.put).toEqual([]);
    expect(calls.complete).toEqual([]);
    expect(queue.getSnapshot().items).toEqual([]);
    expect(calls.removed).toContain('a.heic');
    // Nothing new appeared in the room, so it must not be counted as a new photo.
    expect(calls.added).toEqual([false]);
  });

  it('uploads every photo of a quick burst, in order', async () => {
    const { queue, calls, input } = setup();
    const names = ['1.jpg', '2.jpg', '3.jpg', '4.jpg', '5.jpg'];
    // Shots taken back to back: the next one is queued while earlier ones are still uploading.
    await Promise.all(names.map((name) => queue.enqueue(input(name))));
    await queue.drain();

    expect(calls.start).toEqual(names);
    expect(calls.complete).toEqual(names.map((name) => `p-${name}`));
    expect(calls.added).toEqual([true, true, true, true, true]);
    expect(queue.getSnapshot().items).toEqual([]);
  });

  it('keeps a camera photo taken during the gathering going after the gathering ended', async () => {
    const { queue, state, calls, input, advance } = setup();
    // Taken while the gathering was open, but the connection was down until after it ended.
    state.online = false;
    await queue.enqueue(input('late.heic'));
    await queue.drain();
    expect(queue.getSnapshot().items.map((item) => item.status)).toEqual(['queued']);

    // Back online, first try fails in transfer: still not given up.
    state.online = true;
    state.putFailures = 1;
    await queue.drain();
    expect(queue.getSnapshot().items.map((item) => item.status)).toEqual(['queued']);

    await advance(retryDelay(1));
    // (The resumed item first asks the server whether the files already arrived.)
    expect(calls.complete.at(-1)).toBe('p-late.heic');
    expect(calls.added).toEqual([true]);
    expect(queue.getSnapshot().items).toEqual([]);
    // The server decides by capture time and source, so both must be sent unchanged.
    expect(calls.startBodies.at(-1)).toMatchObject({ source: 'camera', takenAt: '2026-12-25T10:00:00Z' });
  });

  it('stops only when the server itself refuses the photo as GATHERING_CLOSED', async () => {
    const { queue, state, input } = setup();
    state.startError = fail(409, 'GATHERING_CLOSED');
    await queue.enqueue(input('too-late.heic'));
    await queue.drain();

    expect(queue.getSnapshot().items).toMatchObject([{ status: 'failed', errorCode: 'GATHERING_CLOSED' }]);
    expect(uploadStatus(queue.getSnapshot())).toEqual({
      kind: 'failed',
      count: 1,
      message: '모임이 끝나서 올리지 못했어요.',
    });
  });

  it('sends a photo once when the same content is queued twice for a gathering', async () => {
    const { queue, state, calls, input, advance } = setup();
    state.hashes = { 'camera.heic': 'same', 'library-copy.heic': 'same' };
    // The first copy fails once, so it is still waiting when the second copy is reached.
    state.putFailures = 1;
    await queue.enqueue(input('camera.heic'));
    await queue.enqueue({ ...input('library-copy.heic'), source: 'import' });
    await queue.drain();

    expect(queue.getSnapshot().items.map((item) => item.originalUri)).toEqual(['camera.heic']);
    await advance(retryDelay(1));

    expect(queue.getSnapshot().items).toEqual([]);
    expect(calls.start).toEqual(['same', 'same']);
    expect(calls.uploaded).toEqual(['g1', 'g1']);
    expect(calls.removed).toEqual(expect.arrayContaining(['camera.heic', 'library-copy.heic']));
  });

  it('waits for Wi-Fi when cellular uploads are turned off, and goes on when allowed', async () => {
    const { queue, state, calls, input } = setup();
    state.cellular = true;
    state.allowCellular = false;
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(calls.start).toEqual([]);
    expect(queue.getSnapshot().paused).toBe('cellular');
    expect(uploadStatus(queue.getSnapshot())).toEqual({ kind: 'waitingWifi', count: 1 });

    // Back on Wi-Fi.
    state.cellular = false;
    await queue.drain();
    expect(calls.complete).toEqual(['p-a.heic']);
    expect(queue.getSnapshot().paused).toBeNull();
  });

  it('uploads over cellular when the setting allows it', async () => {
    const { queue, state, calls, input } = setup();
    state.cellular = true;
    state.allowCellular = true;
    await queue.enqueue(input('a.heic'));
    await queue.drain();

    expect(calls.complete).toEqual(['p-a.heic']);
  });

  it('clear() drops everything and deletes the local files (logout)', async () => {
    const { queue, state, calls, input, saved } = setup();
    state.online = false;
    await queue.enqueue(input('a.heic'));
    await queue.clear();
    state.online = true;
    await queue.drain();

    expect(saved()).toEqual([]);
    expect(calls.start).toEqual([]);
    expect(calls.removed).toEqual(['a.heic']);
  });
});
