import { VIDEO_HASH_WINDOW_BYTES } from '../../constants';
import { UploadError } from '../errors';

// Identifies a video without reading all of it: SHA-256 over its size (as text), its first and
// its last few megabytes. The server only compares the value.
export async function videoHash(blob: Blob, window: number = VIDEO_HASH_WINDOW_BYTES): Promise<string> {
  try {
    const head = new Uint8Array(await blob.slice(0, window).arrayBuffer());
    const tail = new Uint8Array(await blob.slice(Math.max(0, blob.size - window)).arrayBuffer());
    const size = new TextEncoder().encode(String(blob.size));
    const bytes = new Uint8Array(size.length + head.length + tail.length);
    bytes.set(size);
    bytes.set(head, size.length);
    bytes.set(tail, size.length + head.length);
    const digest = await crypto.subtle.digest('SHA-256', bytes);
    return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, '0')).join('');
  } catch {
    throw new UploadError('FILE');
  }
}
