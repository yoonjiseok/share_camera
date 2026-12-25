import { PREVIEW_EDGE, THUMB_EDGE } from '../constants';
import { UploadError } from './errors';
import type { PreparedFiles, QueueDeps, UploadItem } from './queue';

// Browser preview only. Files are blob: URLs, which do not survive a page reload,
// so the queue is kept in memory and nothing continues in the background.

let memory: UploadItem[] = [];

export const storage: QueueDeps['storage'] = {
  load: async () => memory,
  save: async (items) => {
    memory = items;
  },
};

async function downscale(bitmap: ImageBitmap, edge: number, quality: number): Promise<string> {
  const scale = Math.min(1, edge / Math.max(bitmap.width, bitmap.height));
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  canvas.getContext('2d')?.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality));
  if (!blob) throw new UploadError('FILE');
  return URL.createObjectURL(blob);
}

export const files: QueueDeps['files'] = {
  async prepare(item): Promise<PreparedFiles> {
    try {
      const blob = await (await fetch(item.originalUri)).blob();
      const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
      const contentHash = Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, '0')).join('');
      const bitmap = await createImageBitmap(blob);
      const thumbUri = await downscale(bitmap, THUMB_EDGE, 0.7);
      const previewUri = await downscale(bitmap, PREVIEW_EDGE, 0.85);
      return { thumbUri, previewUri, contentHash, byteSize: blob.size, width: bitmap.width, height: bitmap.height };
    } catch {
      throw new UploadError('FILE');
    }
  },

  async put(url, uri, contentType) {
    try {
      const body = await (await fetch(uri)).blob();
      const response = await fetch(url, { method: 'PUT', headers: { 'Content-Type': contentType }, body });
      if (!response.ok) throw new Error();
    } catch {
      throw new UploadError('UPLOAD_PUT');
    }
  },

  async remove(uris) {
    uris.forEach((uri) => URL.revokeObjectURL(uri));
  },
};

export const network: QueueDeps['network'] = {
  get: async () => ({ online: navigator.onLine, cellular: false }),
};

export function onNetworkChange(listener: () => void): () => void {
  window.addEventListener('online', listener);
  return () => window.removeEventListener('online', listener);
}

export function registerBackgroundDrain(_drain: () => Promise<void>): void {}
