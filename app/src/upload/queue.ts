import type { Photo, PhotoSource, UploadStart, UploadStartRequest } from '../api/types';
import { MAX_ORIGINAL_BYTES, MAX_PREVIEW_BYTES, MAX_THUMB_BYTES } from '../constants';

// Upload queue: photos are queued the moment they are taken or confirmed and sent in order.
// The store is the source of truth, so uploads continue after the page is closed and opened
// again, and two tabs see the same queue. Short-lived upload addresses are never stored or
// logged; a resumed item asks for new ones.

export type PreparedFiles = {
  // Keys of the two downscaled copies in the file store.
  thumbKey: string;
  previewKey: string;
  contentHash: string;
  // What is declared at upload start. Each PUT must send exactly these sizes and types.
  byteSize: number;
  thumbByteSize: number;
  previewByteSize: number;
  thumbMimeType: NonNullable<UploadStartRequest['thumbMimeType']>;
  previewMimeType: NonNullable<UploadStartRequest['previewMimeType']>;
  width: number;
  height: number;
};

type CopyDeclaration = 'thumbByteSize' | 'previewByteSize' | 'thumbMimeType' | 'previewMimeType';
// Items saved by an earlier version have no sizes or types for the copies.
type StoredPrepared = Omit<PreparedFiles, CopyDeclaration> & Partial<Pick<PreparedFiles, CopyDeclaration>>;

export type UploadItem = {
  id: string;
  // Who queued it: a photo is never sent under another login.
  userId: string;
  gatheringId: string;
  source: PhotoSource;
  // Shown in messages about this photo.
  name: string;
  mimeType: UploadStartRequest['mimeType'];
  takenAt: string;
  createdAt: number;
  // The original (location already removed). Owned by the queue: deleted once settled.
  originalKey: string;
  status: 'queued' | 'uploading' | 'failed';
  attempts: number;
  nextAttemptAt: number;
  // Why a failed item stopped; failed items wait for the user to retry or discard them.
  errorCode?: string;
  // The server's own sentence for a refusal.
  errorMessage?: string;
  prepared?: StoredPrepared;
  photoId?: string;
  // Times the server refused the stored files and the photo was started over.
  restarts?: number;
  // Times the browser failed to decode it. Counted apart from the network tries.
  decodeFailures?: number;
};

// A chosen photo that was dropped because trying again cannot help. Kept until the user has
// seen it. A photo just taken is never dropped: it stays as a failed item with its file.
export type DroppedPhoto = {
  id: string;
  userId: string;
  gatheringId: string;
  name: string;
  // 'window': the gathering no longer takes uploads. 'decode': the browser cannot open it.
  // 'refused': an event room's upload period or photo cap; `message` says which.
  // 'left': no longer a member of the room (kicked, or left). 'deleted': the room was deleted.
  reason: 'window' | 'decode' | 'refused' | 'left' | 'deleted';
  message?: string;
};

export type NewUpload = Pick<UploadItem, 'gatheringId' | 'source' | 'name' | 'mimeType' | 'takenAt'> & { blob: Blob };

export type PauseReason = 'offline' | null;
export type QueueSnapshot = {
  items: UploadItem[];
  dropped: DroppedPhoto[];
  paused: PauseReason;
  // The server said there are too many unfinished uploads: waiting before starting more.
  throttled: boolean;
};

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
    // The size in bytes of a stored file.
    size(key: string): Promise<number>;
    // Sends one file to a short-lived address. Must reject on a non-2xx response.
    put(url: string, key: string, contentType: string): Promise<void>;
    remove(keys: string[]): Promise<void>;
  };
  api: {
    // `userId`: the calls fail instead of going out under another participant's session.
    startUpload(gatheringId: string, body: UploadStartRequest, userId: string): Promise<UploadStart>;
    completeUpload(photoId: string, userId: string): Promise<Photo>;
    // Rejects with 403 FORBIDDEN when the participant is no longer in the gathering's room.
    checkAccess(gatheringId: string, userId: string): Promise<unknown>;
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
// Waking (network or page back) brings waiting uploads forward at most this often.
export const MIN_WAKE_SPACING_MS = 5_000;
// Decoding or re-encoding can fail for lack of memory: tried this often before the photo is
// treated as one the browser cannot open.
export const DECODE_ATTEMPTS = 3;
// A photo whose stored files the server refuses is started over at most this many times.
export const MAX_RESTARTS = 2;

// How long no new upload is started after the server answered 429.
export function throttleDelay(times: number): number {
  return Math.min(MAX_DELAY_MS, 15_000 * 2 ** Math.max(0, times - 1));
}

export function retryDelay(attempts: number): number {
  return Math.min(MAX_DELAY_MS, BASE_DELAY_MS * 2 ** Math.max(0, attempts - 1));
}

type Failure = { status?: number; code?: string };

// Errors that will not go away by trying again. Everything else (no network, timeouts,
// server errors, an expired upload address, an expired login) is retried with backoff.
export function isPermanentFailure(error: unknown): boolean {
  const { status, code } = (error ?? {}) as Failure;
  if (code === 'FILE' || code === 'LOCATION' || code === 'DECODE' || code === 'QUOTA' || code === 'SIZE') return true;
  if (code === 'NETWORK' || code === 'UPLOAD_PUT' || code === 'UPLOAD_INCOMPLETE') return false;
  if (typeof status !== 'number') return false;
  return status >= 400 && status < 500 && status !== 401 && status !== 408 && status !== 429;
}

// Earlier versions gave up after eight transient failures. Those items go back in line.
const LEGACY_TRIES = 8;
const TRANSIENT_CODE = /^(NETWORK|UPLOAD_PUT|UPLOAD_INCOMPLETE|INTERNAL|UNKNOWN|UNAUTHORIZED|RATE_LIMITED|undefined|408|5\d\d)$/;
const gaveUpEarlier = (item: UploadItem) =>
  item.status === 'failed' && item.attempts >= LEGACY_TRIES && TRANSIENT_CODE.test(item.errorCode ?? '');

const DROP_REASONS: Record<string, DroppedPhoto['reason']> = {
  GATHERING_CLOSED: 'window',
  DECODE: 'decode',
  UPLOAD_NOT_OPEN_YET: 'refused',
  UPLOAD_PERIOD_OVER: 'refused',
  ROOM_PHOTO_CAP: 'refused',
  UPLOADER_PHOTO_CAP: 'refused',
  FORBIDDEN: 'left',
  ROOM_DELETED: 'deleted',
};

// A refusal (window over, caps, period) stays refused; everything else may be tried again.
export const canRetry = (item: Pick<UploadItem, 'errorCode'>) => {
  const reason = DROP_REASONS[item.errorCode ?? ''];
  return reason === undefined || reason === 'decode';
};

const keysOf = (item: UploadItem) =>
  [item.originalKey, item.prepared?.thumbKey, item.prepared?.previewKey].filter((key) => key !== undefined);

export function createUploadQueue(deps: QueueDeps) {
  let owner: string | null = null;
  let paused: PauseReason = null;
  let snapshot: QueueSnapshot = { items: [], dropped: [], paused, throttled: false };
  // After a 429: no photo without a server row is started before this time.
  let holdUntil = 0;
  let throttles = 0;
  // When the last attempt brought forward by waking was, or will be, made.
  let lastWokenAt = -Infinity;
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
    snapshot = {
      items,
      dropped: stored.dropped.filter((photo) => photo.userId === owner),
      paused,
      throttled: holdUntil > deps.now(),
    };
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

  const removeCopies = (prepared: Pick<PreparedFiles, 'thumbKey' | 'previewKey'>) =>
    deps.files.remove([prepared.thumbKey, prepared.previewKey]).catch(() => {});

  // What to declare for this item. Sizes missing from an older item are read from its stored
  // copies; copies that are gone or over the maximum are made again.
  async function declaration(item: UploadItem): Promise<PreparedFiles | null> {
    const stored = item.prepared;
    if (!stored) return null;
    const size = (key: string) => deps.files.size(key).catch(() => null);
    const thumbByteSize = stored.thumbByteSize ?? (await size(stored.thumbKey));
    const previewByteSize = stored.previewByteSize ?? (await size(stored.previewKey));
    if (thumbByteSize === null || thumbByteSize > MAX_THUMB_BYTES) return null;
    if (previewByteSize === null || previewByteSize > MAX_PREVIEW_BYTES) return null;
    return {
      ...stored,
      thumbByteSize,
      previewByteSize,
      thumbMimeType: stored.thumbMimeType ?? 'image/jpeg',
      previewMimeType: stored.previewMimeType ?? 'image/jpeg',
    };
  }

  // A 400 here means a stored file is not what was declared, and the server removed the photo.
  async function complete(photoId: string, userId: string) {
    try {
      await deps.api.completeUpload(photoId, userId);
    } catch (error) {
      const { code, status } = error as Failure;
      if (status === 400 && code === 'VALIDATION') {
        throw Object.assign(new Error((error as Error).message), { status, code: 'REJECTED_FILE' });
      }
      throw error;
    }
  }

  async function upload(queued: UploadItem): Promise<void> {
    let item = await change(queued.id, { status: 'uploading' });
    if (!item) return;

    // Resumed item: the files may already be in storage (sent just before the page closed).
    if (item.photoId) {
      try {
        await complete(item.photoId, item.userId);
        return finish(item, true);
      } catch (error) {
        const { code } = error as Failure;
        if (code !== 'UPLOAD_INCOMPLETE' && code !== 'NOT_FOUND') throw error;
      }
    }

    let prepared = await declaration(item);
    if (!prepared) {
      const old = item.prepared;
      prepared = await deps.files.prepare(item);
      const next = await change(item.id, { prepared });
      // Discarded while the copies were made: they must not stay behind.
      if (!next) return removeCopies(prepared);
      if (old) await removeCopies(old);
      item = next;
    } else if (item.prepared?.thumbByteSize === undefined || item.prepared.previewByteSize === undefined) {
      const next = await change(item.id, { prepared });
      if (!next) return;
      item = next;
    }
    if (prepared.byteSize > MAX_ORIGINAL_BYTES) throw Object.assign(new Error('SIZE'), { code: 'SIZE' });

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

    const started = await deps.api.startUpload(
      item.gatheringId,
      {
        contentHash: prepared.contentHash,
        byteSize: prepared.byteSize,
        width: prepared.width,
        height: prepared.height,
        mimeType: item.mimeType,
        thumbByteSize: prepared.thumbByteSize,
        previewByteSize: prepared.previewByteSize,
        thumbMimeType: prepared.thumbMimeType,
        previewMimeType: prepared.previewMimeType,
        takenAt: item.takenAt,
        source: item.source,
      },
      item.userId,
    );
    throttles = 0;
    const next = await change(item.id, { photoId: started.photo.id });
    if (!next) return;

    // Null uploads: the server already has this photo from this user. Skip the transfer.
    if (!started.uploads) return finish(next, false);
    await Promise.all([
      deps.files.put(started.uploads.originalUrl, next.originalKey, next.mimeType),
      deps.files.put(started.uploads.thumbUrl, prepared.thumbKey, prepared.thumbMimeType),
      deps.files.put(started.uploads.previewUrl, prepared.previewKey, prepared.previewMimeType),
    ]);
    try {
      await complete(started.photo.id, next.userId);
    } catch (error) {
      // The row is gone: either the photo was taken out, or the participant was.
      if ((error as Failure).code === 'NOT_FOUND') await deps.api.checkAccess(next.gatheringId, next.userId);
      throw error;
    }
    return finish(next, true);
  }

  async function settleFailure(id: string, error: unknown) {
    const current = (await refresh()).find((item) => item.id === id);
    // Discarded by the user while it was uploading.
    if (!current) return;
    const { code, status } = error as Failure;
    // Taken out of the room after it had been sent: it must not go up again, and there is
    // nothing to tell.
    if (code === 'PHOTO_REMOVED') return remove(current);
    const reason = DROP_REASONS[code ?? ''];
    // Only sets how long to wait next: there is no limit on tries.
    const attempts = current.attempts + 1;
    // The server's own sentence, when it sent one.
    const sentence = (error as Error).message !== code ? (error as Error).message : undefined;
    // Not this photo's fault: it waits, as it is, for its own participant or the connection.
    if (code === 'OTHER_PARTICIPANT' || !deps.network.online()) {
      await change(id, { status: 'queued', nextAttemptAt: deps.now() + BASE_DELAY_MS });
    } else if (status === 429) {
      // Nothing is wrong with the photo: wait without counting a try.
      throttles += 1;
      holdUntil = deps.now() + throttleDelay(throttles);
      await change(id, { status: 'queued', nextAttemptAt: current.photoId ? holdUntil : 0 });
    } else if (code === 'REJECTED_FILE') {
      const restarts = (current.restarts ?? 0) + 1;
      // From scratch: a new server row and new copies.
      const fresh = { photoId: undefined, prepared: undefined };
      if (current.prepared) await removeCopies(current.prepared);
      if (restarts > MAX_RESTARTS) {
        await change(id, { ...fresh, status: 'failed', errorCode: code, errorMessage: sentence });
      } else {
        await change(id, { ...fresh, restarts, status: 'queued', nextAttemptAt: deps.now() + retryDelay(restarts) });
      }
    } else if (code === 'DECODE' && (current.decodeFailures ?? 0) + 1 < DECODE_ATTEMPTS) {
      const decodeFailures = (current.decodeFailures ?? 0) + 1;
      await change(id, { status: 'queued', decodeFailures, nextAttemptAt: deps.now() + retryDelay(decodeFailures) });
    } else if (reason) {
      const { userId, gatheringId, name } = current;
      // The server's own sentence names the date or the cap that was reached.
      const message = reason === 'decode' || reason === 'left' || reason === 'deleted' ? undefined : sentence;
      if (current.source === 'camera') {
        await change(id, { status: 'failed', errorCode: code, errorMessage: message });
      } else {
        await deps.storage.addDropped({ id: current.id, userId, gatheringId, name, reason, message });
        await remove(current);
      }
    } else if (isPermanentFailure(error)) {
      await change(id, { status: 'failed', errorCode: code ?? String(status) });
    } else {
      // No connection, a server error, a timeout: it waits and is tried again, for as long
      // as it takes.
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
      // A photo the server already has a row for is not held back: finishing it frees a place.
      const due = (candidate: UploadItem) =>
        candidate.photoId ? candidate.nextAttemptAt : Math.max(candidate.nextAttemptAt, holdUntil);
      const item = waiting.find((candidate) => due(candidate) <= now);
      if (!item) {
        const wait = Math.min(...waiting.map(due)) - now;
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
      holdUntil = 0;
      throttles = 0;
      lastWokenAt = -Infinity;
      cancelTimer?.();
      cancelTimer = null;
      // The page was opened again: nothing waits out an old delay.
      for (const item of await refresh()) {
        if (gaveUpEarlier(item)) {
          await deps.storage.updateItem(item.id, {
            status: 'queued',
            attempts: 0,
            nextAttemptAt: 0,
            errorCode: undefined,
            errorMessage: undefined,
          });
        } else if (item.status === 'queued' && item.nextAttemptAt > 0) {
          await deps.storage.updateItem(item.id, { nextAttemptAt: 0 });
        }
      }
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

    // The network is back or the page is visible again: stop waiting out the backoff. Events
    // that come in quick succession are served once per MIN_WAKE_SPACING_MS.
    async wake(): Promise<void> {
      const now = deps.now();
      const at = Math.max(now, lastWokenAt + MIN_WAKE_SPACING_MS);
      let moved = holdUntil > at;
      if (moved) holdUntil = at;
      for (const item of await refresh()) {
        if (item.status === 'queued' && item.nextAttemptAt > at) {
          await deps.storage.updateItem(item.id, { nextAttemptAt: at });
          moved = true;
        }
      }
      if (moved) lastWokenAt = at;
      await refresh();
      await drain();
    },

    // Puts failed items (or one of them) back in line.
    async retry(id?: string): Promise<void> {
      for (const item of await refresh()) {
        if (item.status === 'failed' && canRetry(item) && (id === undefined || item.id === id)) {
          await deps.storage.updateItem(item.id, {
            status: 'queued',
            attempts: 0,
            restarts: 0,
            decodeFailures: 0,
            nextAttemptAt: 0,
            errorCode: undefined,
            errorMessage: undefined,
          });
        }
      }
      await refresh();
      void drain();
    },

    // Drops an item without uploading it and deletes its files.
    async discard(id: string): Promise<void> {
      const item = (await deps.storage.load()).items.find((other) => other.id === id);
      if (item) await remove(item);
    },

    // The user deleted the room of these gatherings: nothing of theirs is sent or kept.
    async dropGatherings(gatheringIds: ReadonlySet<string>): Promise<void> {
      const { items, dropped } = await deps.storage.load();
      for (const item of items) if (gatheringIds.has(item.gatheringId)) await remove(item);
      for (const photo of dropped) if (gatheringIds.has(photo.gatheringId)) await deps.storage.removeDropped(photo.id);
      await refresh();
    },

    // What was queued by someone who is not the current participant (`userId`, or nobody).
    async stranded(userId: string | null): Promise<UploadItem[]> {
      return (await deps.storage.load()).items.filter((item) => item.userId !== userId);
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
