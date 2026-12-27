import type { PhotoSource, VideoPartUrls, VideoStart, VideoStartRequest, VideoUploadedParts } from '../../api/types';
import { VIDEO_ADDRESS_BATCH, VIDEO_ADDRESS_MAX_AGE_MS, VIDEO_PART_CONCURRENCY, VIDEO_PART_TRIES } from '../../constants';
import { isPermanentFailure, retryDelay, throttleDelay } from '../queue';

// Uploading videos. Unlike photos they are not kept in the browser's storage (too large): the
// file lives in this page's memory, and closing the page loses it. What is kept is a small
// record, so that the next visit can say so; choosing the same file again resumes, because
// the server answers the same content hash with the same video and the parts it already has.
// Addresses are never stored or logged.

export type NewVideo = {
  gatheringId: string;
  name: string;
  source: PhotoSource;
  // The video with its location already removed.
  file: Blob;
  mimeType: VideoStartRequest['mimeType'];
  contentHash: string;
  durationMs: number;
  width: number;
  height: number;
  takenAt: string;
  thumb: Blob;
  preview: Blob;
};

export type VideoRecord = {
  // The photo id of the unfinished video.
  id: string;
  userId: string;
  gatheringId: string;
  name: string;
  byteSize: number;
  contentHash: string;
};

export type VideoUploadStatus = 'uploading' | 'waiting' | 'offline' | 'failed';

export type VideoItem = {
  key: string;
  gatheringId: string;
  name: string;
  source: PhotoSource;
  byteSize: number;
  sent: number;
  status: VideoUploadStatus;
  // Why a failed one stopped.
  message?: string;
  photoId?: string;
};

export type VideoSnapshot = {
  items: VideoItem[];
  // Left by an earlier visit: only choosing the same file again brings them back.
  unfinished: VideoRecord[];
};

export type VideoDeps = {
  api: {
    // Each call fails instead of going out under another participant's session.
    start(gatheringId: string, body: VideoStartRequest, userId: string): Promise<VideoStart>;
    partUrls(photoId: string, partNumbers: number[], userId: string): Promise<VideoPartUrls>;
    parts(photoId: string, userId: string): Promise<VideoUploadedParts>;
    complete(photoId: string, userId: string): Promise<unknown>;
    remove(photoId: string, userId: string): Promise<void>;
  };
  // Sends bytes to a short-lived address; rejects on anything but a 2xx answer.
  // `contentType` null: none is sent.
  put(url: string, body: Blob, contentType: string | null, onProgress: (sent: number) => void, signal: AbortSignal): Promise<void>;
  records: {
    list(): Promise<VideoRecord[]>;
    put(record: VideoRecord): Promise<void>;
    remove(id: string): Promise<void>;
  };
  online(): boolean;
  // Runs `task` while no other tab is sending a video.
  lock(task: () => Promise<void>): Promise<void>;
  setTimer(run: () => void, ms: number): () => void;
  now(): number;
  // Keeps the screen on while true, where the browser can.
  keepAwake(on: boolean): void;
  // The sentence shown for a refusal.
  message(error: unknown): string;
  onUploaded(gatheringId: string): void;
};

type Entry = NewVideo & {
  key: string;
  userId: string;
  view: VideoItem;
  abort: AbortController;
};

type Failure = { status?: number; code?: string; message?: string };

// How often an upload is started over (parts lost, or a file the server refused).
const MAX_RESTARTS = 3;

export function createVideoUploader(deps: VideoDeps) {
  let owner: string | null = null;
  let entries: Entry[] = [];
  let records: VideoRecord[] = [];
  let snapshot: VideoSnapshot = { items: [], unfinished: [] };
  let pumping: Promise<void> | null = null;
  let counter = 0;
  const listeners = new Set<() => void>();
  const wakers = new Set<() => void>();

  function publish() {
    const mine = entries.filter((entry) => entry.userId === owner);
    snapshot = {
      items: mine.map((entry) => entry.view),
      unfinished: records.filter(
        (record) =>
          record.userId === owner &&
          !mine.some(
            (entry) =>
              entry.view.photoId === record.id ||
              (entry.gatheringId === record.gatheringId && entry.contentHash === record.contentHash),
          ),
      ),
    };
    listeners.forEach((listener) => listener());
  }

  function update(entry: Entry, changes: Partial<VideoItem>) {
    entry.view = { ...entry.view, ...changes };
    publish();
  }

  // The stored records only say what was left behind: a failure to read or write them never
  // stops an upload.
  async function saveRecord(record: VideoRecord) {
    records = [...records.filter((other) => other.id !== record.id), record];
    await deps.records.put(record).catch(() => {});
  }

  async function dropRecord(id: string | undefined) {
    if (id === undefined) return;
    records = records.filter((record) => record.id !== id);
    await deps.records.remove(id).catch(() => {});
    publish();
  }

  // Waits, unless woken (network or page back) or the upload is given up.
  function pause(ms: number | null, signal: AbortSignal): Promise<void> {
    return new Promise((resolve) => {
      if (signal.aborted) return resolve();
      const done = () => {
        cancel();
        wakers.delete(done);
        signal.removeEventListener('abort', done);
        resolve();
      };
      const cancel = ms === null ? () => {} : deps.setTimer(done, ms);
      wakers.add(done);
      signal.addEventListener('abort', done);
    });
  }

  const stopIfAborted = (signal: AbortSignal) => {
    if (signal.aborted) throw new Error('aborted');
  };

  async function untilOnline(entry: Entry, signal: AbortSignal) {
    while (!deps.online() && !signal.aborted) {
      update(entry, { status: 'offline' });
      await pause(null, signal);
    }
    stopIfAborted(signal);
  }

  // Sends the missing parts, a few at a time, each with its own retries.
  async function sendParts(entry: Entry, photoId: string, partSize: number, missing: number[], held: number) {
    const size = entry.file.size;
    const addresses = new Map<number, { url: string; at: number }>();
    const queue = [...missing];
    const flying = new Map<number, number>();
    let done = held;
    let asking: Promise<void> | null = null;
    // Stops the other parts when one meets a refusal.
    const stop = new AbortController();
    const abort = () => stop.abort();
    entry.abort.signal.addEventListener('abort', abort);
    if (entry.abort.signal.aborted) abort();
    const report = () => update(entry, { sent: done + [...flying.values()].reduce((sum, bytes) => sum + bytes, 0) });
    report();

    const fresh = (part: number) => {
      const address = addresses.get(part);
      return address && deps.now() - address.at < VIDEO_ADDRESS_MAX_AGE_MS ? address.url : null;
    };

    async function address(part: number): Promise<string> {
      for (;;) {
        const known = fresh(part);
        if (known) return known;
        asking ??= (async () => {
          const wanted = [part, ...queue.filter((other) => !fresh(other))].slice(0, VIDEO_ADDRESS_BATCH);
          const answer = await deps.api.partUrls(photoId, wanted, entry.userId);
          for (const one of answer.parts) addresses.set(one.partNumber, { url: one.url, at: deps.now() });
        })().finally(() => (asking = null));
        await asking;
        stopIfAborted(stop.signal);
      }
    }

    async function sendOne(part: number) {
      const from = (part - 1) * partSize;
      const body = entry.file.slice(from, Math.min(size, from + partSize));
      for (let tries = 1; ; tries += 1) {
        await untilOnline(entry, stop.signal);
        try {
          const url = await address(part);
          await deps.put(
            url,
            body,
            null,
            (sent) => {
              flying.set(part, sent);
              report();
            },
            stop.signal,
          );
          flying.delete(part);
          done += body.size;
          if (entry.view.status !== 'uploading') update(entry, { status: 'uploading' });
          report();
          return;
        } catch (error) {
          flying.delete(part);
          addresses.delete(part);
          stopIfAborted(stop.signal);
          const { status } = error as Failure;
          if (isPermanentFailure(error) || status === 429) throw error;
          if (!deps.online()) {
            // Not the part's fault.
            tries -= 1;
            continue;
          }
          // The storage may have lost the upload: the start and the list will tell.
          if (tries >= VIDEO_PART_TRIES) throw error;
          update(entry, { status: 'waiting' });
          report();
          await pause(retryDelay(tries), stop.signal);
          stopIfAborted(stop.signal);
        }
      }
    }

    let failure: unknown;
    const worker = async () => {
      for (let part = queue.shift(); part !== undefined && !stop.signal.aborted; part = queue.shift()) {
        try {
          await sendOne(part);
        } catch (error) {
          if (!stop.signal.aborted) failure = error;
          stop.abort();
        }
      }
    };
    try {
      await Promise.all(Array.from({ length: VIDEO_PART_CONCURRENCY }, worker));
    } finally {
      entry.abort.signal.removeEventListener('abort', abort);
    }
    if (failure) throw failure;
    stopIfAborted(entry.abort.signal);
  }

  // One pass: start (or resume), posters, missing parts, completion.
  async function attempt(entry: Entry) {
    const signal = entry.abort.signal;
    const started = await deps.api.start(
      entry.gatheringId,
      {
        contentHash: entry.contentHash,
        byteSize: entry.file.size,
        mimeType: entry.mimeType,
        durationMs: entry.durationMs,
        width: entry.width,
        height: entry.height,
        takenAt: entry.takenAt,
        source: entry.source,
        thumbByteSize: entry.thumb.size,
        previewByteSize: entry.preview.size,
        thumbMimeType: 'image/jpeg',
        previewMimeType: 'image/jpeg',
      },
      entry.userId,
    );
    const photoId = started.photo.id;
    const upload = started.upload;
    // Null: the server already has this video.
    if (!upload) return photoId;
    update(entry, { photoId, status: 'uploading' });
    await saveRecord({
      id: photoId,
      userId: entry.userId,
      gatheringId: entry.gatheringId,
      name: entry.name,
      byteSize: entry.file.size,
      contentHash: entry.contentHash,
    });
    stopIfAborted(signal);
    await Promise.all([
      deps.put(upload.thumbUrl, entry.thumb, 'image/jpeg', () => {}, signal),
      deps.put(upload.previewUrl, entry.preview, 'image/jpeg', () => {}, signal),
    ]);
    if (!upload.assembled) {
      const held = await deps.api.parts(photoId, entry.userId);
      if (!held.assembled) {
        const have = new Set(held.parts.map((part) => part.partNumber));
        const missing = Array.from({ length: held.partCount }, (_, i) => i + 1).filter((part) => !have.has(part));
        const bytes = held.parts.reduce((sum, part) => sum + part.byteSize, 0);
        await sendParts(entry, photoId, held.partSize, missing, bytes);
      }
    }
    stopIfAborted(signal);
    update(entry, { sent: entry.file.size });
    await deps.api.complete(photoId, entry.userId);
    return photoId;
  }

  function forget(entry: Entry) {
    entries = entries.filter((other) => other !== entry);
    publish();
  }

  // Sends one video until it is in the room, is refused, or is given up.
  async function run(entry: Entry) {
    const signal = entry.abort.signal;
    let attempts = 0;
    let restarts = 0;
    let throttles = 0;
    while (!signal.aborted && entry.view.status !== 'failed') {
      try {
        await untilOnline(entry, signal);
        update(entry, { status: 'uploading' });
        const photoId = await attempt(entry);
        await dropRecord(photoId);
        forget(entry);
        deps.onUploaded(entry.gatheringId);
        return;
      } catch (error) {
        if (signal.aborted) return;
        const { code, status } = error as Failure;
        if (code === 'PHOTO_REMOVED') {
          await dropRecord(entry.view.photoId);
          forget(entry);
          return;
        }
        // Lost parts, or a file the server threw out: from the beginning.
        const rejected = status === 400 && code === 'VALIDATION' && entry.view.photoId !== undefined;
        if ((code === 'UPLOAD_RESTART_REQUIRED' || rejected) && restarts < MAX_RESTARTS) {
          restarts += 1;
          update(entry, { sent: 0 });
        } else if (!deps.online()) {
          continue;
        } else if (status === 429) {
          throttles += 1;
          update(entry, { status: 'waiting' });
          await pause(throttleDelay(throttles), signal);
        } else if (code === 'FILE') {
          // The phone no longer gives the file: the record stays, so it can be chosen again.
          update(entry, { status: 'failed', message: '동영상 파일을 읽지 못했어요. 다시 골라 주세요.' });
        } else if (code === 'ROOM_DELETED') {
          // Nothing to free or resume: the server dropped the room's uploads with it.
          update(entry, { status: 'failed', message: '방이 지워져서 올리지 못했어요' });
          await dropRecord(entry.view.photoId);
        } else if (code !== 'OTHER_PARTICIPANT' && (isPermanentFailure(error) || code === 'UPLOAD_RESTART_REQUIRED')) {
          update(entry, { status: 'failed', message: deps.message(error) });
          // It will never be sent: free its place under the caps.
          const photoId = entry.view.photoId;
          if (photoId !== undefined) {
            await deps.api.remove(photoId, entry.userId).catch(() => {});
            await dropRecord(photoId);
          }
        } else {
          attempts += 1;
          update(entry, { status: 'waiting' });
          await pause(retryDelay(attempts), signal);
        }
      }
    }
  }

  const next = () => entries.find((entry) => entry.userId === owner && entry.view.status !== 'failed');

  function pump(): Promise<void> {
    pumping ??= (async () => {
      // So that the `finally` below never runs before `pumping` is set.
      await null;
      try {
        for (let entry = next(); entry; entry = next()) {
          const current = entry;
          deps.keepAwake(true);
          await deps.lock(() => run(current));
          // Given up for now (signed out): it starts again with a new signal.
          if (current.abort.signal.aborted) current.abort = new AbortController();
        }
      } finally {
        deps.keepAwake(false);
        pumping = null;
      }
    })();
    return pumping;
  }

  async function load() {
    records = await deps.records.list().catch(() => records);
    publish();
  }

  return {
    enqueue(video: NewVideo): void {
      if (owner === null) throw new Error('not signed in');
      const same = entries.find(
        (entry) =>
          entry.userId === owner && entry.gatheringId === video.gatheringId && entry.contentHash === video.contentHash,
      );
      if (same && same.view.status !== 'failed') return;
      entries = entries.filter((entry) => entry !== same);
      counter += 1;
      const key = `video-${counter}`;
      entries.push({
        ...video,
        key,
        userId: owner,
        abort: new AbortController(),
        view: {
          key,
          gatheringId: video.gatheringId,
          name: video.name,
          source: video.source,
          byteSize: video.file.size,
          sent: 0,
          status: 'uploading',
        },
      });
      publish();
      void pump();
    },

    async setOwner(userId: string | null): Promise<void> {
      if (userId !== owner) entries.filter((entry) => entry.userId === owner).forEach((entry) => entry.abort.abort());
      owner = userId;
      await load();
      void pump();
    },

    // The network is back or the page is visible again.
    wake(): void {
      [...wakers].forEach((wake) => wake());
      void pump();
    },

    retry(): void {
      for (const entry of entries) {
        if (entry.view.status === 'failed') {
          entry.abort = new AbortController();
          entry.view = { ...entry.view, status: 'uploading', message: undefined, sent: 0 };
        }
      }
      publish();
      void pump();
    },

    // Gives up one that is here.
    async discard(key: string): Promise<void> {
      const entry = entries.find((other) => other.key === key);
      if (!entry) return;
      entry.abort.abort();
      forget(entry);
      const photoId = entry.view.photoId;
      if (photoId === undefined) return;
      // Kept on failure: it shows as unfinished and can be dismissed again.
      try {
        await deps.api.remove(photoId, entry.userId);
      } catch (error) {
        if (!isPermanentFailure(error)) return publish();
      }
      await dropRecord(photoId);
    },

    // The user deleted the room of these gatherings: stop and forget, with nothing to tell
    // the server.
    async dropGatherings(gatheringIds: ReadonlySet<string>): Promise<void> {
      const here = entries.filter((entry) => gatheringIds.has(entry.gatheringId));
      here.forEach((entry) => entry.abort.abort());
      entries = entries.filter((entry) => !here.includes(entry));
      publish();
      for (const record of [...records]) if (gatheringIds.has(record.gatheringId)) await dropRecord(record.id);
    },

    // Forgets one left by an earlier visit and frees its place in the room. Rejects when the
    // server could not be told.
    async dismiss(id: string): Promise<void> {
      const record = records.find((other) => other.id === id);
      if (!record) return;
      try {
        await deps.api.remove(id, record.userId);
      } catch (error) {
        // Already gone, or not ours to remove any more.
        if (!isPermanentFailure(error)) throw error;
      }
      await dropRecord(id);
    },

    async reassign(from: string, to: string): Promise<void> {
      entries.forEach((entry) => {
        if (entry.userId === from) entry.userId = to;
      });
      await load();
      for (const record of records) if (record.userId === from) await saveRecord({ ...record, userId: to });
      publish();
    },

    // Used on logout.
    async clear(): Promise<void> {
      entries.forEach((entry) => entry.abort.abort());
      entries = [];
      await load();
      for (const record of [...records]) if (record.userId === owner) await dropRecord(record.id);
      publish();
    },

    subscribe(listener: () => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: (): VideoSnapshot => snapshot,
  };
}

export type VideoUploader = ReturnType<typeof createVideoUploader>;
