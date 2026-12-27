import type { VideoStart, VideoStartRequest } from '../../api/types';
import { videoStatusText } from './status';
import { createVideoUploader, type NewVideo, type VideoDeps, type VideoRecord } from './uploader';

const PART = 10;
const fail = (status: number, code: string) => Object.assign(new Error(code), { status, code });
const flush = async () => {
  for (let i = 0; i < 100; i += 1) await new Promise((resolve) => setImmediate(resolve));
};

const video = (hash = 'hash-a', size = 95): NewVideo => ({
  gatheringId: 'g1',
  name: 'clip.mov',
  source: 'picker',
  file: new Blob([new Uint8Array(size)]),
  mimeType: 'video/quicktime',
  contentHash: hash,
  durationMs: 1000,
  width: 4,
  height: 3,
  takenAt: '2026-12-25T10:00:00Z',
  thumb: new Blob(['t']),
  preview: new Blob(['p']),
});

function setup() {
  let clock = 1_000;
  const state = {
    online: true,
    held: new Set<number>(),
    partFailures: new Map<number, number>(),
    startError: null as Error | null,
    completeErrors: [] as Error[],
    // Keeps every part transfer open until released.
    hold: false,
  };
  const calls = {
    starts: [] as VideoStartRequest[],
    asked: [] as number[][],
    puts: [] as string[],
    removed: [] as string[],
    completed: 0,
    uploaded: [] as string[],
    inFlight: 0,
    most: 0,
  };
  const released: (() => void)[] = [];
  const timers = new Set<{ run: () => void; ms: number }>();
  const records = new Map<string, VideoRecord>();
  const deps: VideoDeps = {
    api: {
      start: async (_, body) => {
        calls.starts.push(body);
        if (state.startError) throw state.startError;
        return {
          photo: { id: `photo-${body.contentHash}` },
          upload: { partSize: PART, partCount: Math.ceil(body.byteSize / PART), assembled: false, thumbUrl: 'thumb', previewUrl: 'preview' },
        } as VideoStart;
      },
      partUrls: async (_, numbers) => {
        calls.asked.push(numbers);
        return { parts: numbers.map((partNumber) => ({ partNumber, byteSize: PART, url: `part-${partNumber}` })), expiresAt: '' };
      },
      parts: async () => ({
        partSize: PART,
        partCount: 10,
        assembled: false,
        parts: [...state.held].map((partNumber) => ({ partNumber, byteSize: PART })),
      }),
      complete: async () => {
        const error = state.completeErrors.shift();
        if (error) throw error;
        calls.completed += 1;
      },
      remove: async (id) => void calls.removed.push(id),
    },
    put: async (url, body, type, onProgress, signal) => {
      const part = Number(url.split('-')[1]);
      if (!part) return void calls.puts.push(url);
      expect(type).toBeNull();
      calls.inFlight += 1;
      calls.most = Math.max(calls.most, calls.inFlight);
      try {
        onProgress(body.size / 2);
        await new Promise<void>((resolve) => {
          if (state.hold) released.push(resolve);
          else setImmediate(resolve);
          signal.addEventListener('abort', () => resolve());
        });
        if (signal.aborted) throw fail(0, 'UPLOAD_PUT');
        const failures = state.partFailures.get(part) ?? 0;
        if (failures > 0) {
          state.partFailures.set(part, failures - 1);
          throw fail(0, 'UPLOAD_PUT');
        }
        calls.puts.push(url);
        state.held.add(part);
      } finally {
        calls.inFlight -= 1;
      }
    },
    records: {
      list: async () => [...records.values()],
      put: async (record) => void records.set(record.id, record),
      remove: async (id) => void records.delete(id),
    },
    online: () => state.online,
    lock: (task) => task(),
    setTimer: (run, ms) => {
      const timer = { run, ms };
      timers.add(timer);
      return () => timers.delete(timer);
    },
    now: () => clock,
    keepAwake: () => {},
    message: (error) => (error as Error).message,
    onUploaded: (id) => calls.uploaded.push(id),
  };
  const uploader = createVideoUploader(deps);
  return {
    uploader,
    state,
    calls,
    records,
    released,
    advance: (ms: number) => (clock += ms),
    // Lets the backoff waits pass.
    async tick() {
      const due = [...timers];
      timers.clear();
      due.forEach((timer) => timer.run());
      await flush();
    },
    parts: () => calls.puts.filter((url) => url.startsWith('part-')),
  };
}

async function started(context = setup()) {
  await context.uploader.setOwner('u1');
  return context;
}

describe('video uploader', () => {
  it('sends posters and every part, three at a time, then completes', async () => {
    const t = await started();
    t.uploader.enqueue(video());
    await flush();
    expect(t.calls.puts).toEqual(expect.arrayContaining(['thumb', 'preview']));
    expect(new Set(t.parts()).size).toBe(10);
    expect(t.calls.most).toBe(3);
    expect(t.calls.asked.every((numbers) => numbers.length <= 6)).toBe(true);
    expect(t.calls.asked.flat().sort((a, b) => a - b)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);
    expect(t.calls.completed).toBe(1);
    expect(t.calls.uploaded).toEqual(['g1']);
    expect(t.records.size).toBe(0);
    expect(t.uploader.getSnapshot()).toEqual({ items: [], unfinished: [] });
  });

  it('sends only the parts the server does not have', async () => {
    const t = await started();
    t.state.held = new Set([1, 2, 3, 4, 5, 6, 7, 8]);
    t.uploader.enqueue(video());
    await flush();
    expect(t.parts().sort()).toEqual(['part-10', 'part-9']);
  });

  it('retries a failed part with a new address', async () => {
    const t = await started();
    t.state.partFailures.set(2, 1);
    t.uploader.enqueue(video());
    await flush();
    expect(t.calls.completed).toBe(0);
    await t.tick();
    expect(t.calls.completed).toBe(1);
    expect(t.calls.asked.flat().filter((part) => part === 2)).toHaveLength(2);
  });

  it('keeps trying for as long as the network fails, and checks with the server', async () => {
    const t = await started();
    t.state.partFailures.set(1, 12);
    t.uploader.enqueue(video());
    await flush();
    for (let i = 0; i < 20; i += 1) await t.tick();
    expect(t.calls.starts.length).toBeGreaterThan(1);
    expect(t.calls.completed).toBe(1);
  });

  it('asks again for an address that has grown old', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    await flush();
    t.advance(60 * 60_000);
    t.state.hold = false;
    t.released.splice(0).forEach((release) => release());
    await flush();
    // Parts 4 to 6 had addresses from the first call.
    expect(t.calls.asked.flat().filter((part) => part === 4)).toHaveLength(2);
    expect(t.calls.completed).toBe(1);
  });

  it('waits offline and goes on when woken', async () => {
    const t = await started();
    t.state.online = false;
    t.uploader.enqueue(video());
    await flush();
    expect(videoStatusText(t.uploader.getSnapshot().items)).toBe('인터넷이 연결되면 동영상 1개를 이어서 올려요 · 0%');
    expect(t.calls.starts).toHaveLength(0);
    t.state.online = true;
    t.uploader.wake();
    await flush();
    expect(t.calls.completed).toBe(1);
  });

  it('shows the share of bytes sent', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    await flush();
    // Half of each of three parts.
    expect(videoStatusText(t.uploader.getSnapshot().items)).toBe('동영상 1개 올리는 중 · 15%');
  });

  it('starts over when the storage lost the parts or the server refused the file', async () => {
    const t = await started();
    t.state.completeErrors = [fail(409, 'UPLOAD_RESTART_REQUIRED'), fail(400, 'VALIDATION')];
    t.uploader.enqueue(video());
    await flush();
    expect(t.calls.starts).toHaveLength(3);
    expect(t.calls.completed).toBe(1);
  });

  it('completes again after UPLOAD_INCOMPLETE', async () => {
    const t = await started();
    t.state.completeErrors = [fail(409, 'UPLOAD_INCOMPLETE')];
    t.uploader.enqueue(video());
    await flush();
    await t.tick();
    expect(t.calls.completed).toBe(1);
  });

  it.each(['VIDEO_ROOM_CAP', 'VIDEO_UPLOADER_CAP', 'VIDEO_NOT_ALLOWED', 'UPLOAD_PERIOD_OVER'])(
    'stops at %s and says why',
    async (code) => {
      const t = await started();
      t.state.startError = fail(409, code);
      t.uploader.enqueue(video());
      await flush();
      expect(t.uploader.getSnapshot().items[0]).toMatchObject({ status: 'failed', message: code });
      expect(t.calls.starts).toHaveLength(1);
    },
  );

  it('frees the place of a video refused at completion', async () => {
    const t = await started();
    t.state.completeErrors = [fail(409, 'VIDEO_ROOM_CAP')];
    t.uploader.enqueue(video());
    await flush();
    expect(t.calls.removed).toEqual(['photo-hash-a']);
    expect(t.records.size).toBe(0);
  });

  it('forgets a video taken out meanwhile', async () => {
    const t = await started();
    t.state.completeErrors = [fail(410, 'PHOTO_REMOVED')];
    t.uploader.enqueue(video());
    await flush();
    expect(t.uploader.getSnapshot()).toEqual({ items: [], unfinished: [] });
  });

  it('leaves a record without the file for the next visit, and resumes the same video', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    await flush();
    const [record] = [...t.records.values()];
    expect(record).toEqual({
      id: 'photo-hash-a',
      userId: 'u1',
      gatheringId: 'g1',
      name: 'clip.mov',
      byteSize: 95,
      contentHash: 'hash-a',
    });
    // The page is opened again.
    const next = setup();
    next.records.set(record.id, record);
    await next.uploader.setOwner('u1');
    expect(next.uploader.getSnapshot().unfinished).toEqual([record]);
    next.state.held = new Set([1, 2, 3]);
    next.uploader.enqueue(video());
    expect(next.uploader.getSnapshot().unfinished).toEqual([]);
    await flush();
    expect(next.parts()).toHaveLength(7);
    expect(next.records.size).toBe(0);
  });

  it('dismisses an unfinished video by removing it', async () => {
    const t = setup();
    t.records.set('p9', { id: 'p9', userId: 'u1', gatheringId: 'g1', name: 'a', byteSize: 1, contentHash: 'h' });
    await t.uploader.setOwner('u1');
    await t.uploader.dismiss('p9');
    expect(t.calls.removed).toEqual(['p9']);
    expect(t.records.size).toBe(0);
  });

  it('stops everything on logout, and never sends under another participant', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    await flush();
    await t.uploader.setOwner('u2');
    await flush();
    expect(t.uploader.getSnapshot()).toEqual({ items: [], unfinished: [] });
    expect(t.calls.completed).toBe(0);
    await t.uploader.setOwner(null);
    await t.uploader.clear();
    expect(t.calls.completed).toBe(0);
  });

  it('gives up one on request', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    await flush();
    await t.uploader.discard(t.uploader.getSnapshot().items[0].key);
    await flush();
    expect(t.calls.removed).toEqual(['photo-hash-a']);
    expect(t.uploader.getSnapshot()).toEqual({ items: [], unfinished: [] });
    expect(t.calls.completed).toBe(0);
  });

  it('takes the same video once, and sends videos one at a time', async () => {
    const t = await started();
    t.state.hold = true;
    t.uploader.enqueue(video());
    t.uploader.enqueue(video());
    t.uploader.enqueue(video('hash-b'));
    await flush();
    expect(t.uploader.getSnapshot().items).toHaveLength(2);
    expect(t.calls.starts).toHaveLength(1);
  });
});

describe('a room its creator deleted', () => {
  it('stops a refused video with the reason and keeps no record', async () => {
    const { uploader, state, calls, records } = setup();
    await uploader.setOwner('u1');
    state.completeErrors.push(fail(410, 'ROOM_DELETED'));
    uploader.enqueue(video());
    await flush();

    expect(uploader.getSnapshot().items).toMatchObject([{ status: 'failed', message: '방이 지워져서 올리지 못했어요' }]);
    expect(records.size).toBe(0);
    expect(calls.removed).toEqual([]);
  });

  it('forgets the videos of a room the user deleted without telling the server', async () => {
    const { uploader, state, calls, records, released } = setup();
    await uploader.setOwner('u1');
    state.hold = true;
    uploader.enqueue(video());
    await flush();
    expect(records.size).toBe(1);

    await uploader.dropGatherings(new Set(['g1']));
    released.forEach((release) => release());
    await flush();

    expect(uploader.getSnapshot()).toEqual({ items: [], unfinished: [] });
    expect(records.size).toBe(0);
    expect(calls.removed).toEqual([]);
    expect(calls.completed).toBe(0);
  });
});
