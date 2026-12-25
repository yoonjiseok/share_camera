// Removes GPS data from the EXIF block of an image file, in place, without touching
// the image data: the file keeps its exact size and every other byte, so nothing is re-encoded.
//
// Covers EXIF blocks that start with "Exif\0\0" + a TIFF header, which is how JPEG files
// and iPhone HEIC files store them. Anything it cannot fully read makes `ok` false, and the
// caller must then refuse to upload the file.
//
// NOT verified on real devices yet: CLAUDE.md lists lossless location removal for HEIC as
// an open item to test. Do not treat this as the answer to that item.

export type GpsRemoval = {
  // False: location data may remain. Do not upload.
  ok: boolean;
  // True when GPS entries were found and wiped.
  removed: boolean;
};

const EXIF_PREFIX = [0x45, 0x78, 0x69, 0x66, 0x00, 0x00]; // "Exif\0\0"
const GPS_IFD_TAG = 0x8825;
// Byte size of one value for each TIFF field type (index = type id).
const TYPE_SIZES = [0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8];

function matches(bytes: Uint8Array, at: number, pattern: readonly number[]): boolean {
  for (let i = 0; i < pattern.length; i += 1) if (bytes[at + i] !== pattern[i]) return false;
  return true;
}

function containsAscii(bytes: Uint8Array, word: string): boolean {
  const pattern = Array.from(word, (char) => char.charCodeAt(0));
  const last = bytes.length - pattern.length;
  for (let i = 0; i <= last; i += 1) {
    if (bytes[i] === pattern[0] && matches(bytes, i, pattern)) return true;
  }
  return false;
}

// Wipes the GPS directory of one TIFF block. Returns null when the block cannot be read safely.
function wipeTiffGps(bytes: Uint8Array, tiff: number): { removed: boolean } | null {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const little = bytes[tiff] === 0x49;
  const inside = (offset: number, length: number) => offset >= tiff && offset + length <= bytes.length;
  const u16 = (at: number) => view.getUint16(at, little);
  const u32 = (at: number) => view.getUint32(at, little);

  if (!inside(tiff, 8)) return null;
  const ifd0 = tiff + u32(tiff + 4);
  if (!inside(ifd0, 2)) return null;
  const count = u16(ifd0);
  if (!inside(ifd0 + 2, count * 12 + 4)) return null;

  let pointerIndex = -1;
  for (let i = 0; i < count; i += 1) {
    if (u16(ifd0 + 2 + i * 12) === GPS_IFD_TAG) pointerIndex = i;
  }
  if (pointerIndex < 0) return { removed: false };

  const pointerEntry = ifd0 + 2 + pointerIndex * 12;
  const gps = tiff + u32(pointerEntry + 8);
  if (!inside(gps, 2)) return null;
  const gpsCount = u16(gps);
  if (!inside(gps + 2, gpsCount * 12 + 4)) return null;

  // Zero every GPS value stored outside its entry, then the entries themselves.
  for (let i = 0; i < gpsCount; i += 1) {
    const entry = gps + 2 + i * 12;
    const size = (TYPE_SIZES[u16(entry + 2)] ?? 0) * u32(entry + 4);
    if (size === 0 && u32(entry + 4) !== 0) return null;
    if (size > 4) {
      const value = tiff + u32(entry + 8);
      if (!inside(value, size)) return null;
      bytes.fill(0, value, value + size);
    }
  }
  bytes.fill(0, gps, gps + 2 + gpsCount * 12 + 4);

  // Drop the pointer to the GPS directory: move the later entries (and the next-IFD
  // offset that follows them) up by one slot and clear the slot that is left over.
  const end = ifd0 + 2 + count * 12 + 4;
  bytes.copyWithin(pointerEntry, pointerEntry + 12, end);
  bytes.fill(0, end - 12, end);
  view.setUint16(ifd0, count - 1, little);
  return { removed: true };
}

export function removeGpsMetadata(bytes: Uint8Array): GpsRemoval {
  let removed = false;
  let blocks = 0;
  const last = bytes.length - 14;
  for (let i = 0; i <= last; i += 1) {
    if (bytes[i] !== 0x45 || !matches(bytes, i, EXIF_PREFIX)) continue;
    const tiff = i + 6;
    const littleEndian = matches(bytes, tiff, [0x49, 0x49, 0x2a, 0x00]);
    const bigEndian = matches(bytes, tiff, [0x4d, 0x4d, 0x00, 0x2a]);
    if (!littleEndian && !bigEndian) continue;
    blocks += 1;
    const result = wipeTiffGps(bytes, tiff);
    if (!result) return { ok: false, removed };
    removed ||= result.removed;
  }

  // An HEIC-style file that declares an Exif item we could not locate: cannot be sure.
  const isIsoMedia = matches(bytes, 4, [0x66, 0x74, 0x79, 0x70]); // "ftyp"
  if (isIsoMedia && blocks === 0 && containsAscii(bytes, 'Exif')) return { ok: false, removed };

  // Location can also sit in XMP text, which this function does not rewrite.
  if (containsAscii(bytes, 'GPSLatitude') || containsAscii(bytes, 'GPSLongitude')) {
    return { ok: false, removed };
  }
  return { ok: true, removed };
}
