import type { Photo } from '../api/types';
import { detectFormat, EXTENSIONS } from '../importing/imageFormat';
import { koreanDay } from '../plan/dates';

// Saving several originals. They are fetched and handed over in bounded batches, so that
// hundreds of originals are never held in memory at once. On phones a batch goes to the
// share sheet ("save images"), elsewhere into one ZIP file per batch.

export type SaveFile = { name: string; blob: Blob };
export type Delivery = 'share' | 'download';

export type SaveState =
  | { phase: 'idle' }
  | { phase: 'fetching'; done: number; total: number }
  // A batch is waiting for a tap: browsers only share or download from a tap.
  | { phase: 'ready'; delivery: Delivery; count: number; done: number; total: number }
  // shared: photos went to the share sheet. folder: photos were downloaded as files.
  | { phase: 'done'; saved: number; failed: number; total: number; shared: boolean; folder: boolean; error?: string };

export type SaveDeps = {
  getUrl(photoId: string): Promise<string>;
  fetchBlob(url: string): Promise<Blob>;
  // True on a phone whose share sheet takes these files.
  canShare(files: SaveFile[]): boolean;
  share(files: SaveFile[]): Promise<void>;
  zip(files: SaveFile[]): Promise<Blob>;
  download(blob: Blob, name: string): void;
  errorMessage(error: unknown): string;
};

export type BatchLimits = { share: { count: number; bytes: number }; zip: { count: number; bytes: number } };

export const BATCH_LIMITS: BatchLimits = {
  // Chrome on Android refuses to share more than 10 files or more than 50 MB at once.
  share: { count: 10, bytes: 50 * 1024 * 1024 },
  zip: { count: 200, bytes: 300 * 1024 * 1024 },
};

export async function fileName(photo: Pick<Photo, 'id' | 'takenAt'>, index: number, blob: Blob): Promise<string> {
  const day = koreanDay(photo.takenAt).replace(/-/g, '');
  // The server keeps the original as uploaded; the real type is in the file itself.
  const format = detectFormat(new Uint8Array(await blob.slice(0, 12).arrayBuffer()));
  const extension = format ? EXTENSIONS[format] : 'jpg';
  return `sharecamera-${day}-${String(index + 1).padStart(3, '0')}-${photo.id.slice(0, 8)}.${extension}`;
}

export function createSaveJob(deps: SaveDeps, limits: BatchLimits = BATCH_LIMITS) {
  let state: SaveState = { phase: 'idle' };
  const listeners = new Set<() => void>();
  // Grows with every start and cancel; work of an older run is thrown away.
  let run = 0;
  let pending: { deliver: () => Promise<boolean> } | null = null;

  function set(next: SaveState) {
    state = next;
    listeners.forEach((listener) => listener());
  }

  async function start(load: () => Promise<Photo[]>): Promise<void> {
    const mine = (run += 1);
    const stale = () => mine !== run;
    pending = null;
    set({ phase: 'fetching', done: 0, total: 0 });

    let saved = 0;
    let failed = 0;
    let done = 0;
    let total = 0;
    let shared = false;
    let folder = false;
    // The share sheet failed: the rest goes into files, each saved with a tap.
    let shareFailed = false;
    let parts = 0;
    try {
      const photos = await load();
      total = photos.length;
      let batch: SaveFile[] = [];
      let bytes = 0;
      let delivery: Delivery | null = null;

      // Hands the collected files over; resolves false when the run was cancelled.
      const flush = async (last: boolean): Promise<boolean> => {
        if (batch.length === 0) return true;
        const files = batch;
        batch = [];
        bytes = 0;
        const count = files.length;

        if (delivery === 'share' && deps.canShare(files)) {
          try {
            return await waitForTap('share', count, () => deps.share(files), () => ((shared = true), (saved += count)));
          } catch {
            shareFailed = true;
            delivery = 'download';
          }
        }
        // One photo is saved as itself; more go into a ZIP.
        const single = total === 1;
        const blob = single ? files[0].blob : await deps.zip(files);
        if (stale()) return false;
        parts += 1;
        const name = single ? files[0].name : `sharecamera${last && parts === 1 ? '' : `-${parts}`}.zip`;
        // Everything in one go needs no extra tap.
        if (last && parts === 1 && !shareFailed) {
          deps.download(blob, name);
          saved += count;
          folder = true;
          return true;
        }
        return waitForTap('download', count, async () => deps.download(blob, name), () => ((folder = true), (saved += count)));
      };

      const waitForTap = (
        kind: Delivery,
        count: number,
        act: () => Promise<void>,
        onDone: () => void,
      ): Promise<boolean> =>
        new Promise((resolve, reject) => {
          const offer = () => {
            pending = {
              // `act` is called before anything is awaited, so the tap still counts.
              deliver: () =>
                act().then(
                  () => {
                    if (stale()) return false;
                    onDone();
                    resolve(true);
                    return true;
                  },
                  (error: unknown) => {
                    // The share sheet was closed: offer the same batch again.
                    if ((error as { name?: string }).name === 'AbortError') {
                      offer();
                      return true;
                    }
                    reject(error);
                    return false;
                  },
                ),
            };
            set({ phase: 'ready', delivery: kind, count, done, total });
          };
          offer();
          cancelled = () => resolve(false);
        });

      for (const [index, photo] of photos.entries()) {
        set({ phase: 'fetching', done, total });
        try {
          const blob = await deps.fetchBlob(await deps.getUrl(photo.id));
          if (stale()) return;
          const file = { name: await fileName(photo, index, blob), blob };
          delivery ??= deps.canShare([file]) ? 'share' : 'download';
          const limit = delivery === 'share' ? limits.share : limits.zip;
          if (batch.length > 0 && (batch.length >= limit.count || bytes + blob.size > limit.bytes)) {
            if (!(await flush(false))) return;
          }
          batch.push(file);
          bytes += blob.size;
        } catch (error) {
          // Login expired: stop instead of failing every remaining photo.
          if ((error as { status?: number }).status === 401) throw error;
          failed += 1;
        }
        done += 1;
        if (stale()) return;
      }
      set({ phase: 'fetching', done, total });
      if (!(await flush(true)) || stale()) return;
      set({ phase: 'done', saved, failed, total, shared, folder });
    } catch (error) {
      if (stale()) return;
      set({ phase: 'done', saved, failed: total - saved, total, shared, folder, error: deps.errorMessage(error) });
    }
  }

  let cancelled: () => void = () => {};

  return {
    start,
    // To be called from a tap while the phase is 'ready'.
    deliver(): void {
      const next = pending;
      pending = null;
      if (next) void next.deliver();
    },
    close(): void {
      run += 1;
      pending = null;
      cancelled();
      set({ phase: 'idle' });
    },
    subscribe(listener: () => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: (): SaveState => state,
  };
}
