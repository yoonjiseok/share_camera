import type { Photo } from '../api/types';
import { DOWNLOAD_SETTLE_MS, ZIP_BATCH_MAX_BYTES, ZIP_BATCH_MAX_FILES } from '../constants';
import { detectFormat, EXTENSIONS } from '../importing/imageFormat';
import { koreanDay } from '../plan/dates';

// Saving several originals. They are fetched and handed over in bounded batches, so that
// hundreds of originals are never held in memory at once. On phones a batch goes to the
// share sheet ("save images"), elsewhere into one ZIP file per batch.

export type SaveFile = { name: string; blob: Blob };
export type Delivery = 'share' | 'download';

// soFar: the gathering still takes photos, so later ones are not in this save.
export type SaveState = { soFar?: true } & (
  | { phase: 'idle' }
  | { phase: 'fetching'; done: number; total: number }
  // A batch is waiting for a tap: browsers only share or download from a tap.
  // `part`: which ZIP file this is, when the photos do not fit into one.
  | { phase: 'ready'; delivery: Delivery; count: number; done: number; total: number; part?: number }
  // shared: photos went to the share sheet. folder: photos were downloaded as files.
  // `videos`: left out of the batches, to be downloaded one at a time (ids).
  | {
      phase: 'done';
      saved: number;
      failed: number;
      total: number;
      shared: boolean;
      folder: boolean;
      error?: string;
      videos?: string[];
    }
);

export type SaveDeps = {
  getUrl(photoId: string): Promise<string>;
  fetchBlob(url: string): Promise<Blob>;
  // True on a phone whose share sheet takes these files.
  canShare(files: SaveFile[]): boolean;
  share(files: SaveFile[]): Promise<void>;
  zip(files: SaveFile[]): Promise<Blob>;
  // The blob's address is released after `keepMs` (a generous default without it).
  download(blob: Blob, name: string, keepMs?: number): void;
  wait(ms: number): Promise<void>;
  errorMessage(error: unknown): string;
};

export type BatchLimits = { share: { count: number; bytes: number }; zip: { count: number; bytes: number } };

export const BATCH_LIMITS: BatchLimits = {
  // Chrome on Android refuses to share more than 10 files or more than 50 MB at once.
  share: { count: 10, bytes: 50 * 1024 * 1024 },
  zip: { count: ZIP_BATCH_MAX_FILES, bytes: ZIP_BATCH_MAX_BYTES },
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
  // Said with every state of the current run.
  let note: { soFar?: true } = {};

  function set(next: SaveState) {
    state = next.phase === 'idle' ? next : { ...next, ...note };
    listeners.forEach((listener) => listener());
  }

  async function start(load: () => Promise<Photo[]>, { soFar = false } = {}): Promise<void> {
    const mine = (run += 1);
    const stale = () => mine !== run;
    pending = null;
    note = soFar ? { soFar: true } : {};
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
    // Only set when there are any.
    let videos: { videos?: string[] } = {};
    try {
      const all = await load();
      // A video is never fetched into memory: the browser downloads it itself.
      const photos = all.filter((photo) => photo.mediaType !== 'video');
      if (photos.length < all.length) {
        videos = { videos: all.filter((photo) => photo.mediaType === 'video').map((video) => video.id) };
      }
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
        const whole = last && parts === 1;
        const name = single ? files[0].name : `sharecamera${whole ? '' : `-${parts}`}.zip`;
        // The ZIP is a copy: the originals need not stay in memory beside it.
        files.length = 0;
        // Everything in one go needs no extra tap.
        if (whole && !shareFailed) {
          deps.download(blob, name);
          saved += count;
          folder = true;
          return true;
        }
        const act = async () => {
          if (last) return deps.download(blob, name);
          // More follows: this ZIP is let go of before the next photos are fetched.
          deps.download(blob, name, DOWNLOAD_SETTLE_MS);
          set({ phase: 'fetching', done, total });
          await deps.wait(DOWNLOAD_SETTLE_MS);
        };
        return waitForTap('download', count, act, () => ((folder = true), (saved += count)), whole ? undefined : parts);
      };

      const waitForTap = (
        kind: Delivery,
        count: number,
        act: () => Promise<void>,
        onDone: () => void,
        part?: number,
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
                    // Lets go of the batch, which this would otherwise keep alive.
                    cancelled = () => {};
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
            set({ phase: 'ready', delivery: kind, count, done, total, part });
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
      set({ phase: 'done', saved, failed, total, shared, folder, ...videos });
    } catch (error) {
      if (stale()) return;
      set({ phase: 'done', saved, failed: total - saved, total, shared, folder, error: deps.errorMessage(error), ...videos });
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
