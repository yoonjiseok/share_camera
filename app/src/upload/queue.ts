import type { Photo, PhotoSource, UploadStart, UploadStartRequest } from '../api/types';

// Upload queue: photos are queued the moment they are taken or confirmed and sent in order.
// The store is the source of truth, so uploads continue after the page is closed and opened
// again, and two tabs see the same queue. Short-lived upload addresses are never stored or
// logged; a resumed item asks for new ones.

export type PreparedFiles = {
  // Keys of the two downscaled copies in the file store.
  thumbKey: string;
  previewKey: string;
  contentHash: string;
  byteSize: number;
  width: number;
  height: number;
};

export type UploadItem = {
  id: string;
  // Who queued it: a photo is never sent under another login.
  userId: string;
  gatheringId: string;
  source: PhotoSource;
  // Shown in messages about this photo.
  name: string;
  mimeType: string;
  takenAt: string;
  createdAt: number;
  // The original (location already removed). Owned by the queue: deleted once settled.
  originalKey: string;
  status: 'queued' | 'uploading' | 'failed';
  attempts: number;
  nextAttemptAt: number;
  // Why a failed item stopped; failed items wait for the user to retry or discard them.
  errorCode?: string;
  prepared?: PreparedFiles;
  photoId?: string;
};

// A photo that was dropped because trying again cannot help. Kept until the user has seen it.
export type DroppedPhoto = {
  id: string;
  userId: string;
  gatheringId: string;
  name: string;
  // 'window': the gathering no longer takes uploads. 'decode': the browser cannot open it.
  // 'refused': an event room's upload period or photo cap; `message` says which.
  reason: 'window' | 'decode' | 'refused';
  message?: string;
};

export type NewUpload = Pick<UploadItem, 'gatheringId' | 'source' | 'name' | 'mimeType' | 'takenAt'> & { blob: Blob };

export type PauseReason = 'offline' | null;
export type QueueSnapshot = { items: UploadItem[]; dropped: DroppedPhoto[]; paused: PauseReason };

export type QueueDeps = {
  storage: {
    load(): Promise<{ items: UploadItem[]; dropped: DroppedPhoto[] }>;
    addItem(item: UploadItem): Promise<void>;
    // Returns undefined, and writes nothing, when the item is gone.
    updateItem(id: string, changes: Partial<UploadItem>): Promise<UploadItem | undefined>;
    removeItem(id: string): Promise<void>;
    addDropped(photo: DroppedPhoto): Promise<void>;
    removeDropped(id: string): Promise<void>;
  };
  files: {
    // Keeps a file and returns its key. Rejects with code 'QUOTA' when there is no room.
    add(blob: Blob): Promise<string>;
    // Makes the two downscaled copies and the content hash.
    prepare(item: UploadItem): Promise<PreparedFiles>;
    // Sends one file to a short-lived address. Must reject on a non-2xx response.
    put(url: string, key: string, contentType: string): Promise<void>;
    remove(keys: string[]): Promise<void>;
  };
  api: {
    startUpload(gatheringId: string, body: UploadStartRequest): Promise<UploadStart>;
    completeUpload(photoId: string): Promise<Photo>;
  };
  network: { online(): boolean };
  // Runs `task` while no other tab is sending.
  lock(task: () => Promise<void>): Promise<void>;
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
  if (code === 'FILE' || code === 'LOCATION' || code === 'DECODE' || code === 'QUOTA') return true;
  if (code === 'NETWORK' || code === 'UPLOAD_PUT' || code === 'UPLOAD_INCOMPLETE') return false;
  if (typeof status !== 'number') return false;
  return status >= 400 && status < 500 && status !== 401 && status !== 408 && status !== 429;
}

const DROP_REASONS: Record<string, DroppedPhoto['reason']> = {
  GATHERING_CLOSED: 'window',
  DECODE: 'decode',
  UPLOAD_NOT_OPEN_YET: 'refused',
  UPLOAD_PERIOD_OVER: 'refused',
  ROOM_PHOTO_CAP: 'refused',
  UPLOADER_PHOTO_CAP: 'refused',
};

const keysOf = (item: UploadItem) =>
  [item.originalKey, item.prepared?.thumbKey, item.prepared?.previewKey].filter((key) => key !== undefined);

export function createUploadQueue(deps: QueueDeps) {
  let owner: string | null = null;
  let paused: PauseReason = null;
  let snapshot: QueueSnapshot = { items: [], dropped: [], paused };
  let draining: Promise<void> | null = null;
  let again = false;
  let cancelTimer: (() => void) | null = null;
  const listeners = new Set<() => void>();

  // Reads the store and publishes what belongs to the current user.
  async function refresh(): Promise<UploadItem[]> {
    const stored = await deps.storage.load();
    const items = stored.items
      .filter((item) => item.userId === owner)
      .sort((a, b) => a.createdAt - b.createdAt || a.id.localeCompare(b.id));
    snapshot = { items, dropped: stored.dropped.filter((photo) => photo.userId === owner), paused };
    listeners.forEach((listener) => listener());
    return items;
  }

  async function remove(item: UploadItem) {
    await deps.storage.removeItem(item.id);
    await deps.files.remove(keysOf(item)).catch(() => {});
    await refresh();
  }

  async function finish(item: UploadItem, added: boolean) {
    await remove(item);
    deps.onUploaded?.(item.gatheringId, added);
  }

  async function change(id: string, changes: Partial<UploadItem>) {
    const next = await deps.storage.updateItem(id, changes);
    await refresh();
    return next;
  }

  async function upload(queued: UploadItem): Promise<void> {
    let item = await change(queued.id, { status: 'uploading' });
    if (!item) return;

    if (!item.prepared) {
      const prepared = await deps.files.prepare(item);
      const next = await change(item.id, { prepared });
      // Discarded while the copies were made: they must not stay behind.
      if (!next) return void (await deps.files.remove([prepared.thumbKey, prepared.previewKey]).catch(() => {}));
      item = next;
    }
    const prepared = item.prepared as PreparedFiles;

    // The same photo queued twice for the same gathering is sent once.
    const { items } = snapshot;
    const position = items.findIndex((other) => other.id === queued.id);
    const duplicate = items
      .slice(0, Math.max(0, position))
      .some(
        (other) =>
          other.gatheringId === queued.gatheringId &&
          other.status !== 'failed' &&
          other.prepared?.contentHash === prepared.contentHash,
      );
    if (duplicate) return finish(item, false);

    // Resumed item: the files may already be in storage (sent just before the page closed).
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
    const next = await change(item.id, { photoId: started.photo.id });
    if (!next) return;

    // Null uploads: the server already has this photo from this user. Skip the transfer.
    if (!started.uploads) return finish(next, false);
    await Promise.all([
      deps.files.put(started.uploads.originalUrl, next.originalKey, next.mimeType),
      deps.files.put(started.uploads.thumbUrl, prepared.thumbKey, 'image/jpeg'),
      deps.files.put(started.uploads.previewUrl, prepared.previewKey, 'image/jpeg'),
    ]);
    await deps.api.completeUpload(started.photo.id);
    return finish(next, true);
  }

  async function settleFailure(id: string, error: unknown) {
    const current = (await refresh()).find((item) => item.id === id);
    // Discarded by the user while it was uploading.
    if (!current) return;
    const { code, status } = error as Failure;
    const reason = DROP_REASONS[code ?? ''];
    if (reason) {
      const { userId, gatheringId, name } = current;
      // The server's own sentence: it names the date or the cap that was reached.
      const message = reason === 'refused' ? (error as Error).message : undefined;
      await deps.storage.addDropped({ id: current.id, userId, gatheringId, name, reason, message });
      await remove(current);
    } else if (isPermanentFailure(error)) {
      await change(id, { status: 'failed', errorCode: code ?? String(status) });
    } else {
      const attempts = current.attempts + 1;
      await change(id, { status: 'queued', attempts, nextAttemptAt: deps.now() + retryDelay(attempts) });
    }
  }

  async function send() {
    for (;;) {
      cancelTimer?.();
      cancelTimer = null;

      const items = await refresh();
      // Whoever holds the lock is the only sender, so a stored "uploading" is left over
      // from a page that was closed: it starts over.
      const waiting = items.filter((item) => item.status !== 'failed');
      const nextPause: PauseReason = waiting.length > 0 && !deps.network.online() ? 'offline' : null;
      if (nextPause !== paused) {
        paused = nextPause;
        await refresh();
      }
      // The owner calls wake() again when the network comes back.
      if (waiting.length === 0 || paused) return;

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
        await settleFailure(item.id, error);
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
          if (owner !== null) await deps.lock(send);
        } while (again);
      } catch {
        // The browser store failed (e.g. full): try again later instead of stopping for good.
        cancelTimer?.();
        cancelTimer = deps.setTimer(() => void drain(), BASE_DELAY_MS);
      } finally {
        draining = null;
      }
    })();
    return draining;
  }

  return {
    drain,

    // The signed-in user, or null. Shows what is left from last time.
    async setOwner(userId: string | null): Promise<void> {
      owner = userId;
      cancelTimer?.();
      cancelTimer = null;
      await refresh();
    },

    // Resolves once the photo is safely stored; sending goes on by itself.
    async enqueue({ blob, ...input }: NewUpload): Promise<void> {
      if (owner === null) throw new Error('not signed in');
      const originalKey = await deps.files.add(blob);
      try {
        await deps.storage.addItem({
          ...input,
          originalKey,
          userId: owner,
          id: deps.newId(),
          createdAt: deps.now(),
          status: 'queued',
          attempts: 0,
          nextAttemptAt: 0,
        });
      } catch (error) {
        await deps.files.remove([originalKey]).catch(() => {});
        throw error;
      }
      await refresh();
      void drain();
    },

    // The network is back or the page is visible again: stop waiting out the backoff.
    async wake(): Promise<void> {
      for (const item of await refresh()) {
        if (item.status === 'queued' && item.nextAttemptAt > 0) await deps.storage.updateItem(item.id, { nextAttemptAt: 0 });
      }
      await refresh();
      await drain();
    },

    // Puts failed items (or one of them) back in line.
    async retry(id?: string): Promise<void> {
      for (const item of await refresh()) {
        if (item.status === 'failed' && (id === undefined || item.id === id)) {
          await deps.storage.updateItem(item.id, { status: 'queued', attempts: 0, nextAttemptAt: 0, errorCode: undefined });
        }
      }
      await refresh();
      void drain();
    },

    // Drops an item without uploading it and deletes its files.
    async discard(id: string): Promise<void> {
      const item = (await refresh()).find((other) => other.id === id);
      if (item) await remove(item);
    },

    // The user has read the message about dropped photos.
    async dismissDropped(ids: string[]): Promise<void> {
      for (const id of ids) await deps.storage.removeDropped(id);
      await refresh();
    },

    // The same person under a new id (a guest merged into their Kakao participant): what
    // was waiting goes up as that participant.
    async reassign(from: string, to: string): Promise<void> {
      const { items } = await deps.storage.load();
      for (const item of items) {
        if (item.userId === from) await deps.storage.updateItem(item.id, { userId: to });
      }
      await refresh();
    },

    // Used on logout: nothing of the previous user may be uploaded under the next login.
    async clear(): Promise<void> {
      cancelTimer?.();
      cancelTimer = null;
      for (const item of await refresh()) await remove(item);
      for (const photo of snapshot.dropped) await deps.storage.removeDropped(photo.id);
      await refresh();
    },

    subscribe(listener: () => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: (): QueueSnapshot => snapshot,
  };
}

export type UploadQueue = ReturnType<typeof createUploadQueue>;
