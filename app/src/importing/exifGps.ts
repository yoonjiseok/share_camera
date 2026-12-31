// Removes location data from an image file, in place, without touching the image data: the
// file keeps its exact size and nothing is re-encoded.
//
// Where EXIF can sit:
// - "Exif\0\0" + a TIFF header anywhere in the file (JPEG, including the extra images of
//   multi-picture files, and iPhone HEIC)
// - an Exif item of a HEIC/HEIF file, located through its item tables
// - the eXIf chunk of a PNG and the EXIF chunk of a WebP, which may hold a bare TIFF block
// Also handled: the location atom of a video appended to a photo (Android "motion photo").
// Location written as text is blanked too (textLocation.ts): XMP in JPEG (also extended
// XMP), PNG, WebP and HEIF, and IPTC blocks of JPEG.
//
// Anything that cannot be fully read makes `ok` false, and the caller must then refuse to
// upload the file. That includes compressed or encoded text, and XMP or IPTC found anywhere
// other than the places above.
//
// Tested on small files written by Apple's ImageIO and on synthetic data. NOT verified on
// photos taken by real phones yet (CLAUDE.md, "확인이 필요한 기술 가정").

import { detectFormat } from './imageFormat';
import { type Cleaned, cleanPhotoshop, cleanXmp, isPlaceName } from './textLocation';

export type GpsRemoval = {
  // False: location data may remain. Do not upload.
  ok: boolean;
  // True when location entries were found and wiped.
  removed: boolean;
};

const EXIF_PREFIX = [0x45, 0x78, 0x69, 0x66, 0x00, 0x00]; // "Exif\0\0"
const GPS_IFD_TAG = 0x8825;
const EXIF_IFD_TAG = 0x8769;
// IPTC and Photoshop blocks inside a TIFF directory: not read, so the file is refused.
const TIFF_TEXT_TAGS = [0x83bb, 0x8649];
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
      if (TIFF_TEXT_TAGS.includes(u16(ifd + 2 + i * 12))) return null;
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

// Parts of the file whose text has been read and cleaned.
type Inspected = [from: number, to: number][];

// A picture stored inside XMP must have nothing to remove: it cannot be rewritten there.
function embeddedIsClean(picture: Uint8Array): boolean {
  const result = removeGpsMetadata(picture);
  return result.ok && !result.removed;
}

const xmpPacket = (bytes: Uint8Array): Cleaned => cleanXmp(bytes, embeddedIsClean);

// Cleans one block that may be split over several parts of the file, as if it were whole.
function cleanJoined(bytes: Uint8Array, parts: Inspected, clean: (block: Uint8Array) => Cleaned): Cleaned {
  const block = new Uint8Array(parts.reduce((sum, [from, to]) => sum + to - from, 0));
  let at = 0;
  for (const [from, to] of parts) {
    block.set(bytes.subarray(from, to), at);
    at += to - from;
  }
  const result = clean(block);
  at = 0;
  for (const [from, to] of parts) {
    bytes.set(block.subarray(at, at + to - from), from);
    at += to - from;
  }
  return result;
}

// The payloads of the JPEG segments `marker` that start with `signature`, in file order and
// wherever they are (also in the extra pictures of a multi-picture file).
function jpegSegments(bytes: Uint8Array, marker: number, signature: string): Inspected | null {
  const found: Inspected = [];
  for (let at = indexOfAscii(bytes, signature); at >= 0; at = indexOfAscii(bytes, signature, at + 1)) {
    if (bytes[at - 4] !== 0xff || bytes[at - 3] !== marker) return null;
    const end = at - 2 + ((bytes[at - 2] << 8) | bytes[at - 1]);
    if (end > bytes.length || end < at + signature.length) return null;
    found.push([at + signature.length, end]);
  }
  return found;
}

function stripJpeg(bytes: Uint8Array, inspected: Inspected): GpsRemoval {
  const main = jpegSegments(bytes, 0xe1, 'http://ns.adobe.com/xap/1.0/\0');
  const extended = jpegSegments(bytes, 0xe1, 'http://ns.adobe.com/xmp/extension/\0');
  const photoshop = jpegSegments(bytes, 0xed, 'Photoshop 3.0\0');
  if (!main || !extended || !photoshop) return { ok: false, removed: false };

  // Extended XMP: 32 bytes of id, the whole length, the offset of this piece, the piece.
  const view = viewOf(bytes);
  const packets = new Map<string, { total: number; offset: number; from: number; to: number }[]>();
  for (const [from, to] of extended) {
    if (to - from < 40) return { ok: false, removed: false };
    const id = ascii(bytes, from, from + 32);
    const piece = { total: view.getUint32(from + 32), offset: view.getUint32(from + 36), from: from + 40, to };
    packets.set(id, [...(packets.get(id) ?? []), piece]);
  }
  const joined: Inspected[] = [];
  for (const pieces of packets.values()) {
    pieces.sort((a, b) => a.offset - b.offset);
    let length = 0;
    for (const piece of pieces) {
      if (piece.offset !== length || piece.total !== pieces[0].total) return { ok: false, removed: false };
      length += piece.to - piece.from;
    }
    if (length !== pieces[0].total) return { ok: false, removed: false };
    joined.push(pieces.map((piece) => [piece.from, piece.to]));
  }

  let removed = false;
  for (const parts of [...main.map((part) => [part]), ...joined]) {
    const result = cleanJoined(bytes, parts, xmpPacket);
    if (!result) return { ok: false, removed };
    removed ||= result.removed;
    inspected.push(...parts);
  }
  if (photoshop.length > 0) {
    const exif = (tiff: Uint8Array) => (isTiffHeader(tiff, 0) ? wipeTiffGps(tiff, 0) : null);
    // One block may continue over several segments.
    const result = cleanJoined(bytes, photoshop, (block) => cleanPhotoshop(block, xmpPacket, exif));
    if (!result) return { ok: false, removed };
    removed ||= result.removed;
    // With its signature, which the last check looks for.
    inspected.push(...photoshop.map(([from, to]): [number, number] => [from - 'Photoshop 3.0\0'.length, to]));
  }
  return { ok: true, removed };
}

const PNG_XMP = 'XML:com.adobe.xmp';

// One PNG text chunk (uncompressed). Returns null when it cannot be read.
function cleanPngText(bytes: Uint8Array, type: string, data: number, end: number, inspected: Inspected): Cleaned {
  const keywordEnd = bytes.indexOf(0, data);
  if (keywordEnd < 0 || keywordEnd >= end || keywordEnd - data > 79) return null;
  const keyword = ascii(bytes, data, keywordEnd);
  // EXIF or IPTC re-encoded as text.
  if (keyword.startsWith('Raw profile type')) return null;

  let value = keywordEnd + 1;
  if (type === 'iTXt') {
    // Compression flag (checked by the caller) and method, language, translated keyword.
    value += 2;
    for (let field = 0; field < 2; field += 1) {
      const zero = bytes.indexOf(0, value);
      if (zero < 0 || zero >= end) return null;
      value = zero + 1;
    }
  }
  if (value > end) return null;
  if (keyword === PNG_XMP) {
    const result = xmpPacket(bytes.subarray(value, end));
    if (result) inspected.push([value, end]);
    return result;
  }
  if (!isPlaceName(keyword)) return { removed: false };
  const removed = bytes.subarray(value, end).some((byte) => byte !== 0x20);
  bytes.fill(0x20, value, end);
  return { removed };
}

function stripPng(bytes: Uint8Array, inspected: Inspected): GpsRemoval {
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
      const keywordEnd = bytes.indexOf(0, data);
      // Compressed text cannot be inspected.
      if (type === 'zTXt' || (type === 'iTXt' && bytes[keywordEnd + 1] !== 0)) return { ok: false, removed };
      const result = cleanPngText(bytes, type, data, end, inspected);
      if (!result) return { ok: false, removed };
      if (result.removed) {
        view.setUint32(end, crc32(bytes.subarray(at + 4, end)));
        removed = true;
      }
    }
    at = end + 4;
  }
  // No IEND: truncated or not what it claims to be.
  return { ok: false, removed };
}

function stripWebp(bytes: Uint8Array, inspected: Inspected): GpsRemoval {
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
    if (ascii(bytes, at, at + 4) === 'XMP ') {
      const result = xmpPacket(bytes.subarray(data, data + size));
      if (!result) return { ok: false, removed };
      removed ||= result.removed;
      inspected.push([data, data + size]);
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

type HeifItem = { type: 'Exif' | 'xmp'; start: number; length: number };

// Where each metadata item of a HEIF file is stored. Null when the item tables cannot be
// read, or when an item's content cannot be inspected (encoded, encrypted, unknown type).
function heifMetadataItems(bytes: Uint8Array): HeifItem[] | null {
  // Anything after the last complete box (an appended motion video) is checked separately.
  const view = viewOf(bytes);
  let meta: Box | null = null;
  for (let at = 0; at + 8 <= bytes.length && !meta; ) {
    let size = view.getUint32(at);
    let header = 8;
    if (size === 1 && at + 16 <= bytes.length) {
      size = view.getUint32(at + 8) * 2 ** 32 + view.getUint32(at + 12);
      header = 16;
    }
    if (size < header || at + size > bytes.length) break;
    if (ascii(bytes, at + 4, at + 8) === 'meta') meta = { type: 'meta', data: at + header, end: at + size };
    at += size;
  }
  if (!meta) return null;
  const inner = boxes(bytes, meta.data + 4, meta.end);
  const iinf = inner?.find((box) => box.type === 'iinf');
  const iloc = inner?.find((box) => box.type === 'iloc');
  if (!iinf || !iloc) return null;

  const entries = boxes(bytes, iinf.data + 4 + (bytes[iinf.data] === 0 ? 2 : 4), iinf.end);
  if (!entries) return null;
  const wanted = new Map<number, HeifItem['type']>();
  for (const entry of entries) {
    const version = bytes[entry.data];
    if (entry.type !== 'infe' || version < 2) return null;
    const wide = version === 3;
    const id = wide ? view.getUint32(entry.data + 4) : view.getUint16(entry.data + 4);
    const typeAt = entry.data + 4 + (wide ? 4 : 2) + 2;
    const type = ascii(bytes, typeAt, typeAt + 4);
    if (type === 'Exif') wanted.set(id, 'Exif');
    if (type !== 'mime') continue;
    // Item name, content type, content encoding.
    const [, contentType, encoding = ''] = ascii(bytes, typeAt + 4, Math.min(entry.end, typeAt + 260)).split('\0');
    // Protected (encrypted) or encoded content cannot be checked for location text.
    if (view.getUint16(typeAt - 2) !== 0 || encoding !== '' || contentType !== 'application/rdf+xml') return null;
    wanted.set(id, 'xmp');
  }

  const version = bytes[iloc.data];
  let at = iloc.data + 4;
  const read = (size: number) => {
    if (at + size > iloc.end || (size !== 0 && size !== 2 && size !== 4 && size !== 8)) throw new Error('iloc');
    const value =
      size === 0 ? 0 : size === 2 ? view.getUint16(at) : size === 4 ? view.getUint32(at) : view.getUint32(at + 4);
    if (size === 8 && view.getUint32(at) !== 0) throw new Error('iloc');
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
    const found: HeifItem[] = [];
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
        const type = wanted.get(id);
        if (!type) continue;
        // Only plain file offsets in one piece are understood.
        if (method !== 0 || extents !== 1) return null;
        found.push({ type, start: base + offset, length });
        located.add(id);
      }
    }
    return located.size === wanted.size ? found : null;
  } catch {
    return null;
  }
}

// An image sequence keeps a movie box, which can carry a location the item tables do not
// list. Looked for up to a second `ftyp`: that is an appended video, which
// stripAppendedVideo wipes. The type is read before the size is trusted.
function hasMovieBox(bytes: Uint8Array): boolean {
  const view = viewOf(bytes);
  for (let at = 0; at + 8 <= bytes.length; ) {
    const type = ascii(bytes, at + 4, at + 8);
    if (type === 'moov') return true;
    if (type === 'ftyp' && at > 0) return false;
    let size = view.getUint32(at);
    let header = 8;
    if (size === 1 && at + 16 <= bytes.length) {
      size = view.getUint32(at + 8) * 2 ** 32 + view.getUint32(at + 12);
      header = 16;
    }
    // Also a box that runs to the end of the file (size 0): nothing follows it.
    if (size < header) return false;
    at += size;
  }
  return false;
}

function stripHeif(bytes: Uint8Array, inspected: Inspected): GpsRemoval {
  if (hasMovieBox(bytes)) return { ok: false, removed: false };
  const items = heifMetadataItems(bytes);
  if (!items) return { ok: false, removed: false };
  let removed = false;
  for (const { type, start, length } of items) {
    if (start + length > bytes.length) return { ok: false, removed };
    let result: Cleaned = null;
    if (type === 'xmp') {
      result = xmpPacket(bytes.subarray(start, start + length));
      inspected.push([start, start + length]);
    } else if (length >= 12) {
      // An Exif item starts with the distance from there to the TIFF header.
      const tiff = start + 4 + viewOf(bytes).getUint32(start);
      if (tiff + 8 > start + length || !isTiffHeader(bytes, tiff)) return { ok: false, removed };
      result = wipeTiffGps(bytes.subarray(0, start + length), tiff);
    }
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

// Signs of XMP or of a location written as text, lower case.
const TEXT_MARKERS = [
  'xmpmeta',
  '<?xpacket',
  'adobe:ns:meta',
  'rdf-syntax-ns',
  'gpslatitude',
  'gpslongitude',
  'com.apple.quicktime.location',
];

// Text outside the places that were read: nothing was cleaned there.
function hasUnreadText(bytes: Uint8Array, inspected: Inspected): boolean {
  const rest = bytes.slice();
  for (const [from, to] of inspected) rest.fill(0, from, to);
  for (let i = 0; i < rest.length; i += 1) if (rest[i] >= 0x41 && rest[i] <= 0x5a) rest[i] += 32;
  if (containsAscii(rest, 'photoshop 3.0\0')) return true;
  // Without its zero bytes, UTF-16 text reads like any other.
  let length = 0;
  for (let i = 0; i < rest.length; i += 1) if (rest[i] !== 0) rest[length++] = rest[i];
  const text = rest.subarray(0, length);
  return TEXT_MARKERS.some((marker) => containsAscii(text, marker));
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

  const inspected: Inspected = [];
  const strip = { jpeg: stripJpeg, png: stripPng, webp: stripWebp, heic: stripHeif }[format];
  const container = strip(bytes, inspected);
  removed ||= container.removed;
  if (!container.ok) return { ok: false, removed };

  const video = stripAppendedVideo(bytes, format);
  removed ||= video.removed;
  if (!video.ok) return { ok: false, removed };

  if (hasUnreadText(bytes, inspected)) return { ok: false, removed };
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
