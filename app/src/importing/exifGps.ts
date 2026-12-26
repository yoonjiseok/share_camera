// Removes location data from an image file, in place, without touching the image data: the
// file keeps its exact size and nothing is re-encoded.
//
// Where EXIF can sit:
// - "Exif\0\0" + a TIFF header anywhere in the file (JPEG, including the extra images of
//   multi-picture files, and iPhone HEIC)
// - an Exif item of a HEIC/HEIF file, located through its item tables
// - the eXIf chunk of a PNG and the EXIF chunk of a WebP, which may hold a bare TIFF block
// Also handled: the location atom of a video appended to a photo (Android "motion photo").
// Location written as text (XMP) is not rewritten: such a file is refused.
//
// Anything that cannot be fully read makes `ok` false, and the caller must then refuse to
// upload the file.
//
// Tested on small files written by Apple's ImageIO and on synthetic data. NOT verified on
// photos taken by real phones yet (CLAUDE.md, "확인이 필요한 기술 가정").

import { detectFormat } from './imageFormat';

export type GpsRemoval = {
  // False: location data may remain. Do not upload.
  ok: boolean;
  // True when location entries were found and wiped.
  removed: boolean;
};

const EXIF_PREFIX = [0x45, 0x78, 0x69, 0x66, 0x00, 0x00]; // "Exif\0\0"
const GPS_IFD_TAG = 0x8825;
const EXIF_IFD_TAG = 0x8769;
const DATE_ORIGINAL_TAG = 0x9003;
// Byte size of one value for each TIFF field type (index = type id).
const TYPE_SIZES = [0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8];

const codes = (text: string) => Array.from(text, (char) => char.charCodeAt(0));

function matches(bytes: Uint8Array, at: number, pattern: readonly number[]): boolean {
  for (let i = 0; i < pattern.length; i += 1) if (bytes[at + i] !== pattern[i]) return false;
  return true;
}

function indexOfAscii(bytes: Uint8Array, word: string, from = 0, to = bytes.length): number {
  const pattern = codes(word);
  const last = Math.min(to, bytes.length) - pattern.length;
  for (let i = bytes.indexOf(pattern[0], from); i >= 0 && i <= last; i = bytes.indexOf(pattern[0], i + 1)) {
    if (matches(bytes, i, pattern)) return i;
  }
  return -1;
}

const containsAscii = (bytes: Uint8Array, word: string) => indexOfAscii(bytes, word) >= 0;
const ascii = (bytes: Uint8Array, from: number, to: number) => String.fromCharCode(...bytes.subarray(from, to));
const viewOf = (bytes: Uint8Array) => new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

const isTiffHeader = (bytes: Uint8Array, at: number) =>
  matches(bytes, at, [0x49, 0x49, 0x2a, 0x00]) || matches(bytes, at, [0x4d, 0x4d, 0x00, 0x2a]);

// Reads one TIFF block. `inside` guards every read.
function tiffReader(bytes: Uint8Array, tiff: number) {
  const view = viewOf(bytes);
  const little = bytes[tiff] === 0x49;
  return {
    view,
    little,
    inside: (offset: number, length: number) => offset >= tiff && offset + length <= bytes.length,
    u16: (at: number) => view.getUint16(at, little),
    u32: (at: number) => view.getUint32(at, little),
  };
}

// Wipes the GPS directory of one TIFF block. Returns null when the block cannot be read safely.
function wipeTiffGps(bytes: Uint8Array, tiff: number): { removed: boolean } | null {
  const { view, little, inside, u16, u32 } = tiffReader(bytes, tiff);
  if (!inside(tiff, 8)) return null;

  let removed = false;
  let offset = u32(tiff + 4);
  const seen = new Set<number>();
  // IFD0, then the directories chained to it (IFD1 describes the thumbnail).
  while (offset !== 0 && !seen.has(offset)) {
    seen.add(offset);
    const ifd = tiff + offset;
    if (!inside(ifd, 2)) return null;
    const count = u16(ifd);
    if (!inside(ifd + 2, count * 12 + 4)) return null;
    offset = u32(ifd + 2 + count * 12);

    let pointerIndex = -1;
    for (let i = 0; i < count; i += 1) {
      if (u16(ifd + 2 + i * 12) === GPS_IFD_TAG) pointerIndex = i;
    }
    if (pointerIndex < 0) continue;

    const pointerEntry = ifd + 2 + pointerIndex * 12;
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
    const end = ifd + 2 + count * 12 + 4;
    bytes.copyWithin(pointerEntry, pointerEntry + 12, end);
    bytes.fill(0, end - 12, end);
    view.setUint16(ifd, count - 1, little);
    removed = true;
  }
  return { removed };
}

// Start offsets of every TIFF block introduced by "Exif\0\0".
function prefixedExifBlocks(bytes: Uint8Array): number[] {
  const found: number[] = [];
  for (let i = indexOfAscii(bytes, 'Exif'); i >= 0; i = indexOfAscii(bytes, 'Exif', i + 1)) {
    if (matches(bytes, i, EXIF_PREFIX) && isTiffHeader(bytes, i + 6)) found.push(i + 6);
  }
  return found;
}

// TIFF start of a chunk that holds EXIF, with or without the prefix. Null: not understood.
function chunkTiff(bytes: Uint8Array, data: number): number | null {
  if (isTiffHeader(bytes, data)) return data;
  if (matches(bytes, data, EXIF_PREFIX) && isTiffHeader(bytes, data + 6)) return data + 6;
  return null;
}

let crcTable: Uint32Array | null = null;

function crc32(bytes: Uint8Array): number {
  crcTable ??= Uint32Array.from({ length: 256 }, (_, index) => {
    let value = index;
    for (let bit = 0; bit < 8; bit += 1) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1;
    return value >>> 0;
  });
  let crc = 0xffffffff;
  for (let i = 0; i < bytes.length; i += 1) crc = crcTable[(crc ^ bytes[i]) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

function stripPng(bytes: Uint8Array): GpsRemoval {
  const view = viewOf(bytes);
  let removed = false;
  for (let at = 8; at + 12 <= bytes.length; ) {
    const length = view.getUint32(at);
    const type = ascii(bytes, at + 4, at + 8);
    const data = at + 8;
    const end = data + length;
    if (end + 4 > bytes.length) return { ok: false, removed };

    if (type === 'IEND') return { ok: true, removed };
    if (type === 'eXIf') {
      const tiff = chunkTiff(bytes, data);
      const result = tiff === null ? null : wipeTiffGps(bytes.subarray(0, end), tiff);
      if (!result) return { ok: false, removed };
      if (result.removed) {
        view.setUint32(end, crc32(bytes.subarray(at + 4, end)));
        removed = true;
      }
    } else if (type === 'zTXt' || type === 'iTXt' || type === 'tEXt') {
      const text = bytes.subarray(data, end);
      const keywordEnd = text.indexOf(0);
      const keyword = ascii(text, 0, Math.max(0, Math.min(keywordEnd, 79)));
      const compressed = type === 'zTXt' || (type === 'iTXt' && text[keywordEnd + 1] !== 0);
      // Metadata we cannot read: compressed XMP, or EXIF re-encoded as a text "profile".
      if (keyword.startsWith('Raw profile type') || (compressed && keyword === 'XML:com.adobe.xmp')) {
        return { ok: false, removed };
      }
    }
    at = end + 4;
  }
  // No IEND: truncated or not what it claims to be.
  return { ok: false, removed };
}

function stripWebp(bytes: Uint8Array): GpsRemoval {
  const view = viewOf(bytes);
  const end = view.getUint32(4, true) + 8;
  if (end > bytes.length) return { ok: false, removed: false };
  let removed = false;
  let at = 12;
  while (at + 8 <= end) {
    const size = view.getUint32(at + 4, true);
    const data = at + 8;
    if (data + size > end) return { ok: false, removed };
    if (ascii(bytes, at, at + 4) === 'EXIF') {
      const tiff = chunkTiff(bytes, data);
      const result = tiff === null ? null : wipeTiffGps(bytes.subarray(0, data + size), tiff);
      if (!result) return { ok: false, removed };
      removed ||= result.removed;
    }
    at = data + size + (size % 2);
  }
  return { ok: true, removed };
}

type Box = { type: string; data: number; end: number };

// The ISO base media boxes between `from` and `to`; null when a size does not add up.
function boxes(bytes: Uint8Array, from: number, to: number): Box[] | null {
  const view = viewOf(bytes);
  const list: Box[] = [];
  for (let at = from; at + 8 <= to; ) {
    let size = view.getUint32(at);
    let header = 8;
    if (size === 1) {
      if (at + 16 > to) return null;
      size = view.getUint32(at + 8) * 2 ** 32 + view.getUint32(at + 12);
      header = 16;
    } else if (size === 0) size = to - at;
    if (size < header || at + size > to) return null;
    list.push({ type: ascii(bytes, at + 4, at + 8), data: at + header, end: at + size });
    at += size;
  }
  return list;
}

// Where each Exif item of a HEIF file is stored. Null when the item tables cannot be read.
function heifExifItems(bytes: Uint8Array): { start: number; length: number }[] | null {
  // Anything after the last complete box (an appended motion video) is checked separately.
  const view = viewOf(bytes);
  let meta: Box | null = null;
  for (let at = 0; at + 8 <= bytes.length && !meta; ) {
    const size = view.getUint32(at);
    if (size < 8 || at + size > bytes.length) break;
    if (ascii(bytes, at + 4, at + 8) === 'meta') meta = { type: 'meta', data: at + 8, end: at + size };
    at += size;
  }
  if (!meta) return null;
  const inner = boxes(bytes, meta.data + 4, meta.end);
  const iinf = inner?.find((box) => box.type === 'iinf');
  const iloc = inner?.find((box) => box.type === 'iloc');
  if (!iinf || !iloc) return null;

  const entries = boxes(bytes, iinf.data + 4 + (bytes[iinf.data] === 0 ? 2 : 4), iinf.end);
  if (!entries) return null;
  const exifIds = new Set<number>();
  for (const entry of entries) {
    const version = bytes[entry.data];
    if (entry.type !== 'infe' || version < 2) return null;
    const wide = version === 3;
    const id = wide ? view.getUint32(entry.data + 4) : view.getUint16(entry.data + 4);
    const typeAt = entry.data + 4 + (wide ? 4 : 2) + 2;
    const type = ascii(bytes, typeAt, typeAt + 4);
    if (type === 'Exif') exifIds.add(id);
    // Compressed XMP cannot be checked for location text.
    if (type === 'mime' && containsAscii(bytes.subarray(typeAt, entry.end), 'deflate')) return null;
  }

  const version = bytes[iloc.data];
  let at = iloc.data + 4;
  const read = (size: number) => {
    if (at + size > iloc.end || (size !== 0 && size !== 2 && size !== 4 && size !== 8)) throw new Error('iloc');
    const value =
      size === 0 ? 0 : size === 2 ? view.getUint16(at) : size === 4 ? view.getUint32(at) : view.getUint32(at + 4);
    at += size;
    return value;
  };
  try {
    const sizes = view.getUint16(at);
    at += 2;
    const offsetSize = sizes >> 12;
    const lengthSize = (sizes >> 8) & 0xf;
    const baseSize = (sizes >> 4) & 0xf;
    const indexSize = version === 0 ? 0 : sizes & 0xf;
    const count = read(version < 2 ? 2 : 4);
    const found: { start: number; length: number }[] = [];
    const located = new Set<number>();
    for (let item = 0; item < count; item += 1) {
      const id = read(version < 2 ? 2 : 4);
      const method = version === 0 ? 0 : read(2) & 0xf;
      read(2); // data reference index
      const base = read(baseSize);
      const extents = read(2);
      for (let extent = 0; extent < extents; extent += 1) {
        read(indexSize);
        const offset = read(offsetSize);
        const length = read(lengthSize);
        if (!exifIds.has(id)) continue;
        // Only plain file offsets in one piece are understood.
        if (method !== 0 || extents !== 1) return null;
        found.push({ start: base + offset, length });
        located.add(id);
      }
    }
    return located.size === exifIds.size ? found : null;
  } catch {
    return null;
  }
}

function stripHeif(bytes: Uint8Array, seenPrefixed: number): GpsRemoval {
  const items = heifExifItems(bytes);
  if (!items) {
    // Tables we cannot read: only safe when the one EXIF block was already found, or none is declared.
    return { ok: seenPrefixed > 0 || !containsAscii(bytes, 'Exif'), removed: false };
  }
  let removed = false;
  for (const { start, length } of items) {
    if (length < 12 || start + length > bytes.length) return { ok: false, removed };
    // An Exif item starts with the distance from there to the TIFF header.
    const tiff = start + 4 + viewOf(bytes).getUint32(start);
    if (tiff + 8 > start + length || !isTiffHeader(bytes, tiff)) return { ok: false, removed };
    const result = wipeTiffGps(bytes.subarray(0, start + length), tiff);
    if (!result) return { ok: false, removed };
    removed ||= result.removed;
  }
  return { ok: true, removed };
}

// A video glued to the end of a photo keeps its own location, in "©xyz" or "loci" atoms.
function stripAppendedVideo(bytes: Uint8Array, format: string): GpsRemoval {
  const video = indexOfAscii(bytes, 'ftyp', format === 'heic' ? 8 : 0);
  if (video < 0) return { ok: true, removed: false };
  const view = viewOf(bytes);
  let removed = false;
  if (indexOfAscii(bytes, 'loci', video) >= 0) return { ok: false, removed };
  for (let at = indexOfAscii(bytes, '\xa9xyz', video); at >= 0; at = indexOfAscii(bytes, '\xa9xyz', at + 4)) {
    const size = view.getUint32(at - 4);
    if (size < 8 || size > 256 || at - 4 + size > bytes.length) return { ok: false, removed };
    bytes.fill(0, at + 4, at - 4 + size);
    removed = true;
  }
  return { ok: true, removed };
}

export function removeGpsMetadata(bytes: Uint8Array): GpsRemoval {
  const format = detectFormat(bytes);
  if (!format) return { ok: false, removed: false };

  let removed = false;
  const prefixed = prefixedExifBlocks(bytes);
  for (const tiff of prefixed) {
    const result = wipeTiffGps(bytes, tiff);
    if (!result) return { ok: false, removed };
    removed ||= result.removed;
  }

  const container =
    format === 'png'
      ? stripPng(bytes)
      : format === 'webp'
        ? stripWebp(bytes)
        : format === 'heic'
          ? stripHeif(bytes, prefixed.length)
          : { ok: true, removed: false };
  removed ||= container.removed;
  if (!container.ok) return { ok: false, removed };

  const video = stripAppendedVideo(bytes, format);
  removed ||= video.removed;
  if (!video.ok) return { ok: false, removed };

  // Location written as text, which this function does not rewrite.
  if (['GPSLatitude', 'GPSLongitude', 'com.apple.quicktime.location'].some((word) => containsAscii(bytes, word))) {
    return { ok: false, removed };
  }
  return { ok: true, removed };
}

// EXIF dates look like "2026:12:25 14:03:59", in the camera's local time.
export function parseExifDate(value: string | undefined): string | null {
  const match = value?.match(/^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})/);
  if (!match) return null;
  const [year, month, day, hour, minute, second] = match.slice(1).map(Number);
  if (year === 0 || month === 0) return null;
  const date = new Date(year, month - 1, day, hour, minute, second);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

// The capture time written by the camera, or null when the file does not say.
export function readTakenAt(bytes: Uint8Array): string | null {
  const starts = prefixedExifBlocks(bytes);
  const chunk = indexOfAscii(bytes, 'eXIf');
  if (chunk >= 0 && isTiffHeader(bytes, chunk + 4)) starts.push(chunk + 4);
  for (const tiff of starts) {
    const { inside, u16, u32 } = tiffReader(bytes, tiff);
    const find = (ifd: number, tag: number) => {
      if (!inside(ifd, 2) || !inside(ifd + 2, u16(ifd) * 12)) return null;
      for (let i = 0; i < u16(ifd); i += 1) if (u16(ifd + 2 + i * 12) === tag) return ifd + 2 + i * 12;
      return null;
    };
    if (!inside(tiff, 8)) continue;
    const pointer = find(tiff + u32(tiff + 4), EXIF_IFD_TAG);
    if (pointer === null) continue;
    const entry = find(tiff + u32(pointer + 8), DATE_ORIGINAL_TAG);
    if (entry === null) continue;
    const value = tiff + u32(entry + 8);
    if (!inside(value, 19)) continue;
    const date = parseExifDate(ascii(bytes, value, value + 19));
    if (date) return date;
  }
  return null;
}
