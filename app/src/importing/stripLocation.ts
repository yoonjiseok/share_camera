import type { UploadStartRequest } from '../api/types';
import { UploadError } from '../upload/errors';
import { readTakenAt, removeGpsMetadata } from './exifGps';
import { detectFormat, MIME_TYPES } from './imageFormat';

export type StrippedPhoto = {
  // The bytes to upload: the chosen file with its location wiped, never re-encoded.
  blob: Blob;
  mimeType: UploadStartRequest['mimeType'];
  // Capture time written in the file, or null.
  takenAt: string | null;
};

// THE one place where location is removed before upload: every file the user takes or
// chooses passes through here before it is hashed, queued or sent. Nothing assumes the
// browser or the photo picker already removed it.
// Throws UploadError: 'FILE' cannot be read, 'FORMAT' not an accepted image,
// 'LOCATION' the location may still be in it.
export async function stripLocation(file: Blob): Promise<StrippedPhoto> {
  let bytes: Uint8Array<ArrayBuffer>;
  try {
    bytes = new Uint8Array(await file.arrayBuffer());
  } catch {
    throw new UploadError('FILE');
  }
  const format = detectFormat(bytes);
  if (!format) throw new UploadError('FORMAT');
  const takenAt = readTakenAt(bytes);
  let ok = false;
  try {
    ({ ok } = removeGpsMetadata(bytes));
  } catch {
    // A damaged file that reads out of bounds is treated as "cannot be sure".
  }
  if (!ok) throw new UploadError('LOCATION');
  const mimeType = MIME_TYPES[format];
  return { blob: new Blob([bytes], { type: mimeType }), mimeType, takenAt };
}
