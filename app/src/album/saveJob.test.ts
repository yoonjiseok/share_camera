import type { Photo } from '../api/types';
import { createSaveJob, type SaveDeps, type SaveFile, type SaveState } from './saveJob';

const photos = (count: number) =>
  Array.from({ length: count }, (_, index) => ({ id: `photo-${index}xxxx`, takenAt: '2026-12-25T10:00:00Z' }) as Photo);

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function setup({ phone = false } = {}) {
  const calls = { downloads: [] as string[], shared: [] as number[], zipped: [] as string[][], fetched: 0, held: 0 };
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
    download: (_blob, name) => void calls.downloads.push(name),
    errorMessage: () => '로그인이 만료됐어요.',
  };
  const job = createSaveJob(deps, { share: { count: 2, bytes: 1_000 }, zip: { count: 3, bytes: 1_000 } });
  const phase = () => job.getSnapshot() as SaveState & { count?: number; saved?: number; failed?: number };
  return { job, calls, state, phase };
}

describe('saving originals', () => {
  it('downloads one photo as itself, named after its real type', async () => {
    const { job, calls, phase } = setup({ phone: true });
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
    expect(phase()).toMatchObject({ phase: 'ready', delivery: 'download', count: 3 });
    expect(calls.fetched).toBe(4);
    job.deliver();
    await flush();
    job.deliver();
    await flush();
    job.deliver();
    await done;

    expect(calls.downloads).toEqual(['sharecamera-1.zip', 'sharecamera-2.zip', 'sharecamera-3.zip']);
    expect(phase()).toMatchObject({ phase: 'done', saved: 7 });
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
