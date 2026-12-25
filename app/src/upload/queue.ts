import type { Photo, PhotoSource, UploadStart, UploadStartRequest } from '../api/types';

// Upload queue: photos are queued the moment they are taken and sent in order.
// The list is persisted, so uploads continue after the app is closed and reopened.
// Short-lived upload addresses are never stored or logged; a resumed item asks for new ones.

export type PreparedFiles = {
  thumbUri: string;
  previewUri: string;
  contentHash: string;
  byteSize: number;
  width: number;
  height: number;
};

export type UploadItem = {
  id: string;
  gatheringId: string;
  source: PhotoSource;
  // The untouched original. Owned by the queue: deleted after a successful upload.
  originalUri: string;
  mimeType: string;
  takenAt: string;
  status: 'queued' | 'uploading' | 'failed';
  attempts: number;
  nextAttemptAt: number;
  // Why a failed item stopped; failed items wait for the user to retry or discard them.
  errorCode?: string;
  prepared?: PreparedFiles;
  photoId?: string;
};

export type NewUpload = Pick<UploadItem, 'gatheringId' | 'source' | 'originalUri' | 'mimeType' | 'takenAt'>;

export type PauseReason = 'offline' | 'cellular' | null;
export type QueueSnapshot = { items: UploadItem[]; paused: PauseReason };

export type QueueDeps = {
  storage: { load(): Promise<UploadItem[]>; save(items: UploadItem[]): Promise<void> };
  files: {
    // Makes the two downscaled copies and the content hash on the device.
    prepare(item: UploadItem): Promise<PreparedFiles>;
    // Sends one file to a short-lived address. Must reject on a non-2xx response.
    put(url: string, uri: string, contentType: string): Promise<void>;
    remove(uris: string[]): Promise<void>;
  };
  api: {
    startUpload(gatheringId: string, body: UploadStartRequest): Promise<UploadStart>;
    completeUpload(photoId: string): Promise<Photo>;
  };
  network: { get(): Promise<{ online: boolean; cellular: boolean }> };
  allowCellular(): Promise<boolean>;
  newId(): string;
  now(): number;
  // Returns a function that cancels the timer.
  setTimer(run: () => void, ms: number): () => void;
  // A queued photo is settled: `added` is true when it reached the room now, false when
  // the room already had it (same content), so nothing new appeared.
  onUploaded?(gatheringId: string, added: boolean): void;
};

const BASE_DELAY_MS = 2_000;
const MAX_DELAY_MS = 5 * 60_000;

export function retryDelay(attempts: number): number {
  return Math.min(MAX_DELAY_MS, BASE_DELAY_MS * 2 ** Math.max(0, attempts - 1));
}

type Failure = { status?: number; code?: string };

// Errors that will not go away by trying again. Everything else (no network, timeouts,
// server errors, an expired upload address, an expired login) is retried with backoff.
export function isPermanentFailure(error: unknown): boolean {
  const { status, code } = (error ?? {}) as Failure;
  if (code === 'FILE' || code === 'LOCATION') return true;
  if (code === 'NETWORK' || code === 'UPLOAD_PUT' || code === 'UPLOAD_INCOMPLETE') return false;
  if (typeof status !== 'number') return false;
  return status >= 400 && status < 500 && status !== 401 && status !== 408 && status !== 429;
}

export function createUploadQueue(deps: QueueDeps) {
  let items: UploadItem[] = [];
  let paused: PauseReason = null;
  let snapshot: QueueSnapshot = { items, paused };
  let loaded: Promise<void> | null = null;
  let draining: Promise<void> | null = null;
  let again = false;
  let cancelTimer: (() => void) | null = null;
  const listeners = new Set<() => void>();

  function emit() {
    snapshot = { items: [...items], paused };
    listeners.forEach((listener) => listener());
  }

  async function commit() {
    emit();
    await deps.storage.save(items);
  }

  function load(): Promise<void> {
    loaded ??= deps.storage.load().then((stored) => {
      // An item that was mid-upload when the app closed starts over.
      items = [
        ...stored.map((item) => (item.status === 'uploading' ? { ...item, status: 'queued' as const } : item)),
        ...items,
      ];
      emit();
    });
    return loaded;
  }

  function update(id: string, changes: Partial<UploadItem>): UploadItem | undefined {
    let next: UploadItem | undefined;
    items = items.map((item) => (item.id === id ? (next = { ...item, ...changes }) : item));
    return next;
  }

  async function finish(item: UploadItem, added: boolean) {
    items = items.filter((other) => other.id !== item.id);
    await commit();
    await deps.files
      .remove([item.originalUri, item.prepared?.thumbUri, item.prepared?.previewUri].filter((uri) => uri !== undefined))
      .catch(() => {});
    deps.onUploaded?.(item.gatheringId, added);
  }

  async function upload(queued: UploadItem) {
    let item = update(queued.id, { status: 'uploading' }) ?? queued;
    emit();

    if (!item.prepared) {
      const prepared = await deps.files.prepare(item);
      item = update(item.id, { prepared }) ?? item;
      await commit();
    }
    const prepared = item.prepared as PreparedFiles;

    // The same photo queued twice for the same gathering is sent once.
    const duplicate = items.some(
      (other) =>
        other.id !== item.id &&
        other.gatheringId === item.gatheringId &&
        other.status !== 'failed' &&
        other.prepared?.contentHash === prepared.contentHash &&
        items.indexOf(other) < items.indexOf(item),
    );
    if (duplicate) return finish(item, false);

    // Resumed item: the files may already be in storage (e.g. sent while the app was closed).
    if (item.photoId) {
      try {
        await deps.api.completeUpload(item.photoId);
        return finish(item, true);
      } catch (error) {
        const { code } = error as Failure;
        if (code !== 'UPLOAD_INCOMPLETE' && code !== 'NOT_FOUND') throw error;
      }
    }

    const started = await deps.api.startUpload(item.gatheringId, {
      contentHash: prepared.contentHash,
      byteSize: prepared.byteSize,
      width: prepared.width,
      height: prepared.height,
      mimeType: item.mimeType,
      takenAt: item.takenAt,
      source: item.source,
    });
    item = update(item.id, { photoId: started.photo.id }) ?? item;
    await commit();

    // Null uploads: the server already has this photo from this user. Skip the transfer.
    if (!started.uploads) return finish(item, false);
    await Promise.all([
      deps.files.put(started.uploads.originalUrl, item.originalUri, item.mimeType),
      deps.files.put(started.uploads.thumbUrl, prepared.thumbUri, 'image/jpeg'),
      deps.files.put(started.uploads.previewUrl, prepared.previewUri, 'image/jpeg'),
    ]);
    await deps.api.completeUpload(started.photo.id);
    return finish(item, true);
  }

  async function run() {
    await load();
    for (;;) {
      cancelTimer?.();
      cancelTimer = null;

      const waiting = items.filter((item) => item.status === 'queued');
      if (waiting.length === 0) {
        if (paused) {
          paused = null;
          emit();
        }
        return;
      }

      const network = await deps.network.get();
      const nextPause: PauseReason = !network.online
        ? 'offline'
        : network.cellular && !(await deps.allowCellular())
          ? 'cellular'
          : null;
      if (nextPause !== paused) {
        paused = nextPause;
        emit();
      }
      // The owner calls drain() again when the network or the cellular setting changes.
      if (paused) return;

      const now = deps.now();
      const item = waiting.find((candidate) => candidate.nextAttemptAt <= now);
      if (!item) {
        const wait = Math.min(...waiting.map((candidate) => candidate.nextAttemptAt)) - now;
        cancelTimer = deps.setTimer(() => void drain(), Math.max(wait, 0));
        return;
      }

      try {
        await upload(item);
      } catch (error) {
        const current = items.find((other) => other.id === item.id);
        // Discarded by the user while it was uploading.
        if (!current) continue;
        if (isPermanentFailure(error)) {
          const { code, status } = error as Failure;
          update(item.id, { status: 'failed', errorCode: code ?? String(status) });
        } else {
          const attempts = current.attempts + 1;
          update(item.id, {
            status: 'queued',
            attempts,
            nextAttemptAt: deps.now() + retryDelay(attempts),
          });
        }
        await commit();
      }
    }
  }

  // Sends everything that can be sent now. Safe to call at any time and from anywhere.
  function drain(): Promise<void> {
    if (draining) {
      again = true;
      return draining;
    }
    draining = (async () => {
      try {
        do {
          again = false;
          await run();
        } while (again);
      } finally {
        draining = null;
      }
    })();
    return draining;
  }

  return {
    drain,

    async enqueue(input: NewUpload): Promise<void> {
      await load();
      items = [...items, { ...input, id: deps.newId(), status: 'queued', attempts: 0, nextAttemptAt: 0 }];
      await commit();
      void drain();
    },

    // Puts failed items (or one of them) back in line.
    async retry(id?: string): Promise<void> {
      await load();
      items = items.map((item) =>
        item.status === 'failed' && (id === undefined || item.id === id)
          ? { ...item, status: 'queued', attempts: 0, nextAttemptAt: 0, errorCode: undefined }
          : item,
      );
      await commit();
      void drain();
    },

    // Drops an item without uploading it and deletes its local files.
    async discard(id: string): Promise<void> {
      await load();
      const item = items.find((other) => other.id === id);
      if (!item) return;
      items = items.filter((other) => other.id !== id);
      await commit();
      await deps.files
        .remove([item.originalUri, item.prepared?.thumbUri, item.prepared?.previewUri].filter((uri) => uri !== undefined))
        .catch(() => {});
    },

    // Used on logout: nothing of the previous user may be uploaded under the next login.
    async clear(): Promise<void> {
      await load();
      const uris = items.flatMap((item) =>
        [item.originalUri, item.prepared?.thumbUri, item.prepared?.previewUri].filter((uri) => uri !== undefined),
      );
      items = [];
      cancelTimer?.();
      cancelTimer = null;
      await commit();
      await deps.files.remove(uris).catch(() => {});
    },

    subscribe(listener: () => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: (): QueueSnapshot => snapshot,
  };
}

export type UploadQueue = ReturnType<typeof createUploadQueue>;
