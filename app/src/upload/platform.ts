import { VIDEO_STALL_TIMEOUT_MS } from '../constants';
import { UploadError } from './errors';
import type { PreparedFiles, QueueDeps } from './queue';
import { addBlob, getBlob, removeBlobs } from './store';
import { makeCopies } from './thumbnails';
import type { VideoDeps } from './video/uploader';

// Browser side of the upload queue: hashing, downscaled copies, transfer, network, locking.

// A transfer that has not finished in this time is given up and tried again: at least a
// minute, plus the time the file takes at 50KB/s.
const transferTimeout = (bytes: number) => 60_000 + bytes / 50;

function toHex(buffer: ArrayBuffer): string {
  return Array.from(new Uint8Array(buffer), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

async function original(key: string): Promise<Blob> {
  const blob = await getBlob(key).catch(() => null);
  if (!blob) throw new UploadError('FILE');
  return blob;
}

let persistenceAsked = false;

export const files: QueueDeps['files'] = {
  add(blob) {
    // Asks the browser not to throw the waiting photos away when space runs short. It may
    // refuse; Safari can still clear a site that has not been visited for seven days.
    if (!persistenceAsked) {
      persistenceAsked = true;
      void navigator.storage?.persist?.().catch(() => {});
    }
    return addBlob(blob);
  },

  async prepare(item): Promise<PreparedFiles> {
    const blob = await original(item.originalKey);
    let contentHash: string;
    try {
      // The hash covers the exact bytes that are uploaded.
      contentHash = toHex(await crypto.subtle.digest('SHA-256', await blob.arrayBuffer()));
    } catch {
      throw new UploadError('FILE');
    }
    const { thumb, preview, width, height } = await makeCopies(blob);
    const thumbKey = await addBlob(thumb);
    const previewKey = await addBlob(preview).catch(async (error) => {
      await removeBlobs([thumbKey]);
      throw error;
    });
    return {
      thumbKey,
      previewKey,
      contentHash,
      byteSize: blob.size,
      thumbByteSize: thumb.size,
      previewByteSize: preview.size,
      // The copies are always canvas JPEGs.
      thumbMimeType: 'image/jpeg',
      previewMimeType: 'image/jpeg',
      width,
      height,
    };
  },

  async size(key) {
    return (await original(key)).size;
  },

  async put(url, key, contentType) {
    const body = await original(key);
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), transferTimeout(body.size));
    try {
      const response = await fetch(url, {
        method: 'PUT',
        headers: { 'Content-Type': contentType },
        body,
        signal: abort.signal,
      });
      if (!response.ok) throw new Error();
    } catch {
      throw new UploadError('UPLOAD_PUT');
    } finally {
      clearTimeout(timer);
    }
  },

  remove: removeBlobs,
};

export const network: QueueDeps['network'] = { online: () => navigator.onLine };

// Web Locks keeps two tabs from sending the same photo. Without it the server still
// refuses to store the same photo twice.
const namedLock =
  (name: string): QueueDeps['lock'] =>
  async (task) => {
    if (!navigator.locks) return task();
    await navigator.locks.request(name, task);
  };

export const lock = namedLock('sharecamera-upload');
// Its own lock: a long video must not hold the photos back.
export const videoLock = namedLock('sharecamera-video');

// XMLHttpRequest, for the progress of what is being sent. Given up when nothing moves.
export const videoPut: VideoDeps['put'] = (url, body, contentType, onProgress, signal) =>
  new Promise((resolve, reject) => {
    const request = new XMLHttpRequest();
    let timer: ReturnType<typeof setTimeout>;
    const stalled = () => {
      clearTimeout(timer);
      timer = setTimeout(() => request.abort(), VIDEO_STALL_TIMEOUT_MS);
    };
    const abort = () => request.abort();
    const settle = (ok: boolean) => {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
      if (ok) resolve();
      else reject(new UploadError('UPLOAD_PUT'));
    };
    if (signal.aborted) return settle(false);
    request.open('PUT', url);
    if (contentType) request.setRequestHeader('Content-Type', contentType);
    request.upload.onprogress = (event) => {
      stalled();
      onProgress(event.loaded);
    };
    request.onload = () => settle(request.status >= 200 && request.status < 300);
    request.onerror = request.onabort = () => settle(false);
    signal.addEventListener('abort', abort);
    stalled();
    request.send(body);
  });

let wakeLock: Promise<WakeLockSentinel | null> | null = null;
let awake = false;

// Keeps the screen from turning off during a video upload, where the browser can.
export function keepAwake(on: boolean): void {
  awake = on;
  if (on) {
    wakeLock ??= navigator.wakeLock?.request('screen').then(
      (sentinel) => {
        // The browser takes it back when the page is hidden: asked again on the next call.
        sentinel.addEventListener('release', () => (wakeLock = null));
        if (!awake) void sentinel.release();
        return sentinel;
      },
      () => null,
    ) ?? null;
  } else {
    void wakeLock?.then((sentinel) => sentinel?.release());
    wakeLock = null;
  }
}

// True only where the browser says so (not on iPhone).
export const onCellular = () =>
  (navigator as Navigator & { connection?: { type?: string } }).connection?.type === 'cellular';
