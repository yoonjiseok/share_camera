import type { Photo } from '../api/types';
import { DOWNLOAD_SETTLE_MS } from '../constants';
import { createSaveJob, type SaveDeps, type SaveFile, type SaveState } from './saveJob';

const photos = (count: number) =>
  Array.from({ length: count }, (_, index) => ({ id: `photo-${index}xxxx`, takenAt: '2026-12-25T10:00:00Z' }) as Photo);

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function setup({ phone = false } = {}) {
  const calls = { downloads: [] as string[], shared: [] as number[], zipped: [] as string[][], fetched: 0, kept: [] as (number | undefined)[], waits: [] as number[] };
  const state = { failing: new Set<string>(), shareError: null as Error | null, unauthorized: false };
  const deps: SaveDeps = {
    getUrl: async (id) => {
      if (state.unauthorized) throw Object.assign(new Error(), { status: 401 });
      return id;
    },
    fetchBlob: async (url) => {
      if (state.failing.has(url)) throw new Error('gone');
      calls.fetched += 1;
      return new Blob([new Uint8Array([0xff, 0xd8, 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0])]);
    },
    canShare: () => phone,
    share: async (files: SaveFile[]) => {
      if (state.shareError) throw state.shareError;
      calls.shared.push(files.length);
    },
    zip: async (files) => {
      calls.zipped.push(files.map((file) => file.name));
      return new Blob(['zip']);
    },
    download: (_blob, name, keepMs) => {
      calls.downloads.push(name);
      calls.kept.push(keepMs);
    },
    wait: async (ms) => void calls.waits.push(ms),
    errorMessage: () => '로그인이 만료됐어요.',
  };
  const job = createSaveJob(deps, { share: { count: 2, bytes: 1_000 }, zip: { count: 3, bytes: 1_000 } });
  const phase = () => job.getSnapshot() as SaveState & { count?: number; saved?: number; failed?: number };
  return { job, calls, state, phase };
}

describe('saving originals', () => {
  it('gives one photo on a phone to the share sheet, like several', async () => {
    const { job, calls, phase } = setup({ phone: true });
    const done = job.start(async () => photos(1));
    await flush();
    expect(phase()).toMatchObject({ phase: 'ready', delivery: 'share', count: 1 });
    job.deliver();
    await done;

    expect(calls.shared).toEqual([1]);
    expect(calls.downloads).toEqual([]);
  });

  it('downloads one photo as itself, named after its real type', async () => {
    const { job, calls, phase } = setup();
    await job.start(async () => photos(1));

    expect(calls.downloads).toEqual(['sharecamera-20261225-001-photo-0x.jpg']);
    expect(calls.zipped).toEqual([]);
    expect(phase()).toMatchObject({ phase: 'done', saved: 1, failed: 0 });
  });

  it('puts several photos into one ZIP on a desktop', async () => {
    const { job, calls, phase } = setup();
    await job.start(async () => photos(3));

    expect(calls.downloads).toEqual(['sharecamera.zip']);
    expect(calls.zipped[0]).toHaveLength(3);
    expect(phase()).toMatchObject({ phase: 'done', saved: 3, total: 3 });
  });

  it('splits many photos into bounded ZIP files and fetches no further until one is saved', async () => {
    const { job, calls, phase } = setup();
    const done = job.start(async () => photos(7));
    await flush();

    // Three are held; the fourth is what showed that the batch was full.
    expect(phase()).toMatchObject({ phase: 'ready', delivery: 'download', count: 3, part: 1 });
    expect(calls.fetched).toBe(4);
    job.deliver();
    await flush();
    job.deliver();
    await flush();
    job.deliver();
    await done;

    expect(calls.downloads).toEqual(['sharecamera-1.zip', 'sharecamera-2.zip', 'sharecamera-3.zip']);
    // Each but the last is released, and waited for, before more is fetched.
    expect(calls.kept).toEqual([DOWNLOAD_SETTLE_MS, DOWNLOAD_SETTLE_MS, undefined]);
    expect(calls.waits).toEqual([DOWNLOAD_SETTLE_MS, DOWNLOAD_SETTLE_MS]);
    expect(phase()).toMatchObject({ phase: 'done', saved: 7 });
  });

  it('fetches nothing more while the browser takes a ZIP over', async () => {
    let settled: () => void = () => {};
    let fetched = 0;
    const jpeg = new Blob([new Uint8Array([0xff, 0xd8, 0xff])]);
    const job = createSaveJob(
      {
        getUrl: async (id) => id,
        fetchBlob: async () => ((fetched += 1), jpeg),
        canShare: () => false,
        share: async () => {},
        zip: async () => new Blob(['zip']),
        download: () => {},
        wait: () => new Promise((resolve) => (settled = resolve)),
        errorMessage: () => '',
      },
      { share: { count: 1, bytes: 100 }, zip: { count: 1, bytes: 100 } },
    );
    void job.start(async () => photos(3));
    await flush();
    job.deliver();
    await flush();
    expect(job.getSnapshot()).toMatchObject({ phase: 'fetching' });
    expect(fetched).toBe(2);

    settled();
    await flush();
    expect(fetched).toBe(3);
    expect(job.getSnapshot()).toMatchObject({ phase: 'ready', part: 2 });
    job.close();
  });

  it('hands photos to the share sheet on a phone, one tap per batch', async () => {
    const { job, calls, state, phase } = setup({ phone: true });
    const done = job.start(async () => photos(3));
    await flush();
    expect(phase()).toMatchObject({ phase: 'ready', delivery: 'share', count: 2 });

    // Closing the share sheet offers the same batch again.
    state.shareError = Object.assign(new Error(), { name: 'AbortError' });
    job.deliver();
    await flush();
    expect(phase()).toMatchObject({ phase: 'ready', count: 2 });

    state.shareError = null;
    job.deliver();
    await flush();
    expect(phase()).toMatchObject({ phase: 'ready', count: 1 });
    job.deliver();
    await done;

    expect(calls.shared).toEqual([2, 1]);
    expect(phase()).toMatchObject({ phase: 'done', saved: 3, shared: true });
  });

  it('counts the photos it could not fetch and saves the rest', async () => {
    const { job, state, phase } = setup();
    state.failing.add('photo-1xxxx');
    await job.start(async () => photos(3));
    expect(phase()).toMatchObject({ phase: 'done', saved: 2, failed: 1, total: 3 });
  });

  it('stops when the login has expired', async () => {
    const { job, state, calls, phase } = setup();
    state.unauthorized = true;
    await job.start(async () => photos(3));
    expect(phase()).toMatchObject({ phase: 'done', saved: 0, failed: 3 });
    expect(calls.downloads).toEqual([]);
  });

  it('stops quietly when closed while waiting', async () => {
    const { job, calls, phase } = setup({ phone: true });
    const done = job.start(async () => photos(3));
    await flush();
    job.close();
    await done;

    expect(phase()).toEqual({ phase: 'idle' });
    expect(calls.shared).toEqual([]);
  });

  it('says so when there is nothing to save', async () => {
    const { job, phase } = setup();
    await job.start(async () => []);
    expect(phase()).toMatchObject({ phase: 'done', total: 0 });
  });
});

// Chrome on Android refuses to share more than 10 files or 50 MB at once.
describe('sharing on Android Chrome', () => {
  async function run(count: number, size: number, refuse: (files: SaveFile[]) => boolean) {
    const shared: number[] = [];
    const zipped: number[] = [];
    const jpeg = new Uint8Array(size);
    jpeg.set([0xff, 0xd8, 0xff]);
    const blob = new Blob([jpeg]);
    const job = createSaveJob({
      getUrl: async (id) => id,
      fetchBlob: async () => blob,
      canShare: () => true,
      share: async (files) => {
        if (refuse(files)) throw Object.assign(new Error(), { name: 'DataError' });
        shared.push(files.length);
      },
      zip: async (files) => (zipped.push(files.length), new Blob(['zip'])),
      download: () => {},
      wait: async () => {},
      errorMessage: () => '실패',
    });
    const done = job.start(async () => photos(count));
    for (let tap = 0; tap < 20 && job.getSnapshot().phase !== 'done'; tap += 1) {
      await new Promise((resolve) => setTimeout(resolve, 5));
      job.deliver();
    }
    await done;
    return { shared, zipped, state: job.getSnapshot() };
  }
  const chrome = (files: SaveFile[]) =>
    files.length > 10 || files.reduce((sum, file) => sum + file.blob.size, 0) > 50 * 1024 * 1024;

  it('shares 25 photos ten at a time', async () => {
    const { shared, state } = await run(25, 100, chrome);
    expect(shared).toEqual([10, 10, 5]);
    expect(state).toMatchObject({ phase: 'done', saved: 25, failed: 0 });
  });

  it('keeps a batch within 50 MB', async () => {
    const { shared, state } = await run(5, 20 * 1024 * 1024, chrome);
    expect(shared).toEqual([2, 2, 1]);
    expect(state).toMatchObject({ phase: 'done', saved: 5 });
  });

  it('puts the rest into a ZIP when sharing fails for another reason than a cancel', async () => {
    let calls = 0;
    const { shared, zipped, state } = await run(25, 100, () => (calls += 1) > 1);
    expect(shared).toEqual([10]);
    expect(zipped.reduce((a, b) => a + b, 0)).toBe(15);
    expect(state).toMatchObject({ phase: 'done', saved: 25, failed: 0, folder: true });
  });
});

describe('saving videos', () => {
  const mixed = (): Photo[] => [...photos(2), { id: 'video-1', takenAt: '2026-12-25T10:00:00Z', mediaType: 'video' } as Photo];

  it.each([false, true])('leaves them out of the batches and never fetches one (phone: %s)', async (phone) => {
    const { job, calls } = setup({ phone });
    void job.start(async () => mixed());
    await flush();
    if (phone) {
      job.deliver();
      await flush();
    }
    expect(calls.fetched).toBe(2);
    expect(job.getSnapshot()).toMatchObject({ phase: 'done', total: 2, saved: 2, videos: ['video-1'] });
  });

  it('only lists them when there is nothing else', async () => {
    const { job, calls } = setup();
    await job.start(async () => mixed().slice(2));
    expect(calls.fetched).toBe(0);
    expect(job.getSnapshot()).toMatchObject({ phase: 'done', total: 0, videos: ['video-1'] });
  });
});

describe('saving from a gathering that still takes photos', () => {
  it('says so while saving, and not on the next run', async () => {
    const { job, phase } = setup({ phone: true });
    void job.start(async () => photos(2), { soFar: true });
    await flush();
    expect(phase()).toMatchObject({ phase: 'ready', soFar: true });
    job.close();
    void job.start(async () => photos(2));
    await flush();
    expect(phase().soFar).toBeUndefined();
  });
});
