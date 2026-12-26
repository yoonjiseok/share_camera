import type { UploadStartRequest } from '../api/types';

// The image formats the site accepts, recognised by their first bytes. File names and the
// type the browser reports are not trusted.

export type ImageFormat = 'jpeg' | 'png' | 'webp' | 'heic';

export const MIME_TYPES: Record<ImageFormat, UploadStartRequest['mimeType']> = {
  jpeg: 'image/jpeg',
  png: 'image/png',
  webp: 'image/webp',
  heic: 'image/heic',
};

export const EXTENSIONS: Record<ImageFormat, string> = { jpeg: 'jpg', png: 'png', webp: 'webp', heic: 'heic' };

// What the file inputs offer. HEIF is listed so iPhones hand over the original.
export const ACCEPTED_TYPES = 'image/jpeg,image/heic,image/heif,image/png,image/webp';

// Still-image HEIF brands. Video brands (mp4, qt, …) are deliberately absent.
const HEIF_BRANDS = ['heic', 'heix', 'heim', 'heis', 'hevc', 'hevx', 'mif1', 'msf1', 'heif'];

const ascii = (bytes: Uint8Array, from: number, to: number) => String.fromCharCode(...bytes.subarray(from, to));

// Null: not a format we accept. 12 bytes are enough.
export function detectFormat(bytes: Uint8Array): ImageFormat | null {
  if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) return 'jpeg';
  if (bytes[0] === 0x89 && ascii(bytes, 1, 8) === 'PNG\r\n\x1a\n') return 'png';
  if (ascii(bytes, 0, 4) === 'RIFF' && ascii(bytes, 8, 12) === 'WEBP') return 'webp';
  if (ascii(bytes, 4, 8) === 'ftyp' && HEIF_BRANDS.includes(ascii(bytes, 8, 12))) return 'heic';
  return null;
}
