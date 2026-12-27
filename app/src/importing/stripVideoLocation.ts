// Removes location data from an MP4 or MOV file without re-encoding and without reading the
// media into memory: only the metadata boxes are read, changed in place (every size and offset
// stays, so the sample tables stay right) and put back between untouched slices of the file.
//
// What is neutralised:
// - everything in `udta` except `meta` (©xyz, loci, XMP_, maker blocks such as GPMF)
// - `meta` items (QuickTime keys or iTunes style) whose key names a location, or whose value
//   holds coordinates, XMP location or Exif; `xml ` boxes that name a location
// - XMP `uuid` boxes (cleaned by the text rules), every other `uuid` box (wiped)
// - unknown boxes at the top level, in `moov` and in `trak`, and the old data in free space
// - every track that is not picture, sound or timecode, unless it is a `mebx` track whose keys
//   are readable and name no location: the track is dropped and its samples in `mdat` zeroed
//
// Refused (the caller must not upload): no `moov`, compressed or oversized metadata, sizes that
// do not add up, items or XMP that cannot be read, a `gps ` box, a track to drop whose samples
// cannot be located, or anything that still looks like a location afterwards.
//
// Not looked into: the coded picture and sound themselves (some dashcams write positions there).
// NOT verified on files from real phones yet (CLAUDE.md, "확인이 필요한 기술 가정").

import { VIDEO_METADATA_MAX_BYTES } from '../constants';
import { UploadError } from '../upload/errors';
import { removeGpsMetadata } from './exifGps';
import { cleanXmp } from './textLocation';

export type VideoMimeType = 'video/mp4' | 'video/quicktime';

export type StrippedVideo = {
  // Slices of the original with the changed metadata between them. Same size as the file.
  blob: Blob;
  mimeType: VideoMimeType;
  // Capture time written in the file, or null.
  takenAt: string | null;
  // Displayed size of the picture track, for browsers that cannot decode it. 0: none found.
  width: number;
  height: number;
  removed: boolean;
};

type Box = { type: string; start: number; data: number; end: number };
type Patch = { at: number; length: number; bytes?: Uint8Array<ArrayBuffer> };
type Range = { from: number; to: number };

const refuse = (): never => {
  throw new UploadError('LOCATION');
};

const ascii = (bytes: Uint8Array, from: number, to: number) => {
  let text = '';
  for (let i = from; i < Math.min(to, bytes.length); i += 8192) {
    text += String.fromCharCode(...bytes.subarray(i, Math.min(i + 8192, to, bytes.length)));
  }
  return text;
};
const viewOf = (bytes: Uint8Array) => new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
const u32 = (bytes: Uint8Array, at: number) => (at + 4 <= bytes.length ? viewOf(bytes).getUint32(at) : refuse());
const u64 = (bytes: Uint8Array, at: number) => {
  const value = u32(bytes, at) * 2 ** 32 + u32(bytes, at + 4);
  return Number.isSafeInteger(value) ? value : refuse();
};

const LOCATION_KEY = /location|gps|latitude|longitude|altitude|geotag|geolocation|iso6709|©xyz|^loci$/i;
const LOCATION_WORDS = /gps|latitude|longitude|location|coordinates/i;
// "+37.5665+126.9780/" (ISO 6709).
const COORDINATES = /[+-]\d{2}(\.\d+)?[+-]\d{3}\.\d+|[+-]\d{2}\.\d+[+-]\d{3}/;

// An XMP property with something in it; its name alone stays after the value was blanked.
const GPS_VALUE = /gps(latitude|longitude)\s*(=\s*["']|>)[^\S\0]*[^\s"'<]/i;

// True when the bytes visibly hold a position.
function holdsPosition(bytes: Uint8Array): boolean {
  const raw = ascii(bytes, 0, bytes.length);
  // Without zero bytes, UTF-16 text reads like any other.
  return [raw, raw.replace(/\0/g, '')].some(
    (text) => COORDINATES.test(text) || GPS_VALUE.test(text) || /©xyz|Exif\0\0/.test(text),
  );
}

// The boxes between `from` and `to`. Leftover bytes must be zero padding.
function children(bytes: Uint8Array, from: number, to: number): Box[] {
  const list: Box[] = [];
  let at = from;
  while (at + 8 <= to) {
    let size = u32(bytes, at);
    let header = 8;
    if (size === 0 && bytes.subarray(at, to).every((byte) => byte === 0)) return list;
    if (size === 1) {
      if (at + 16 > to) return refuse();
      size = u64(bytes, at + 8);
      header = 16;
    } else if (size === 0) size = to - at;
    if (size < header || at + size > to) return refuse();
    list.push({ type: ascii(bytes, at + 4, at + 8), start: at, data: at + header, end: at + size });
    at += size;
  }
  if (bytes.subarray(at, to).some((byte) => byte !== 0)) return refuse();
  return list;
}

const FREE = [0x66, 0x72, 0x65, 0x65]; // "free"

function zero(bytes: Uint8Array, from: number, to: number, state: State) {
  if (bytes.subarray(from, to).some((byte) => byte !== 0)) {
    bytes.fill(0, from, to);
    state.removed = true;
  }
}

// Turns a box into free space of the same size.
function wipe(bytes: Uint8Array, box: Box, state: State) {
  if (box.type !== 'free') {
    bytes.set(FREE, box.start + 4);
    state.removed = true;
  }
  zero(bytes, box.data, box.end, state);
}

type State = {
  removed: boolean;
  // Sample data of dropped tracks, in file offsets.
  dropped: Range[];
  droppedTrack: boolean;
  fragmented: boolean;
  width: number;
  height: number;
  createdAt: number;
};

const newState = (): State => ({
  removed: false,
  dropped: [],
  droppedTrack: false,
  fragmented: false,
  width: 0,
  height: 0,
  createdAt: 0,
});

function cleanXmpPayload(payload: Uint8Array, state: State) {
  const result = cleanXmp(payload, (picture) => {
    const check = removeGpsMetadata(picture);
    return check.ok && !check.removed;
  });
  if (!result) refuse();
  state.removed ||= result!.removed;
}

const XMP_UUID = 'be7acfcb97a942e89c71999491e3afac';
const SPHERICAL_UUID = 'ffcc8263f8554a938814587a02521fdd';
const hex = (bytes: Uint8Array) => Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');

function cleanUuid(bytes: Uint8Array, box: Box, state: State) {
  if (box.end - box.data < 16) return refuse();
  const id = hex(bytes.subarray(box.data, box.data + 16));
  const payload = bytes.subarray(box.data + 16, box.end);
  if (id === XMP_UUID) return cleanXmpPayload(payload, state);
  // 360 video needs its box; it has no place for a position.
  if (id === SPHERICAL_UUID && !LOCATION_WORDS.test(ascii(payload, 0, payload.length)) && !holdsPosition(payload)) return;
  wipe(bytes, box, state);
}

// The key names of a QuickTime `keys` box, in order.
function keyNames(bytes: Uint8Array, box: Box): string[] {
  const count = u32(bytes, box.data + 4);
  const names: string[] = [];
  let at = box.data + 8;
  for (let i = 0; i < count; i += 1) {
    const size = u32(bytes, at);
    if (size < 8 || at + size > box.end) return refuse();
    names.push(ascii(bytes, at + 8, at + size));
    at += size;
  }
  return names;
}

function cleanMeta(bytes: Uint8Array, meta: Box, state: State, depth: number) {
  if (depth > 6) return refuse();
  // QuickTime's `meta` holds boxes at once; ISO's has four bytes of version and flags first.
  const from =
    ascii(bytes, meta.data + 4, meta.data + 8) === 'hdlr'
      ? meta.data
      : ascii(bytes, meta.data + 8, meta.data + 12) === 'hdlr'
        ? meta.data + 4
        : // Nothing but padding.
          bytes.subarray(meta.data, meta.end).every((byte) => byte === 0)
          ? meta.end
          : refuse();
  const inner = children(bytes, from, meta.end);
  const keys = inner.find((box) => box.type === 'keys');
  const names = keys ? keyNames(bytes, keys) : [];
  for (const box of inner) {
    if (box.type === 'hdlr' || box.type === 'keys' || box.type === 'dinf') continue;
    if (box.type === 'ilst') {
      for (const item of children(bytes, box.data, box.end)) {
        if (item.type === 'free') {
          zero(bytes, item.data, item.end, state);
          continue;
        }
        const index = u32(bytes, item.start + 4);
        let name = item.type;
        if (keys && index >= 1 && index <= names.length) name = names[index - 1];
        // A numbered item with no key: what it is cannot be told.
        else if (index < 0x01000000) return refuse();
        if (name === '----') {
          name = children(bytes, item.data, item.end)
            .filter((part) => part.type === 'name')
            .map((part) => ascii(bytes, part.data + 4, part.end))
            .join();
        }
        const value = bytes.subarray(item.data, item.end);
        if (LOCATION_KEY.test(name) || holdsPosition(value)) wipe(bytes, item, state);
      }
    } else if (box.type === 'xml ') {
      const payload = bytes.subarray(box.data, box.end);
      const text = ascii(payload, 0, payload.length).replace(/\0/g, '');
      if (LOCATION_WORDS.test(text) || holdsPosition(payload)) wipe(bytes, box, state);
    } else if (box.type === 'udta') cleanUdta(bytes, box, state, depth + 1);
    else if (box.type === 'meta') cleanMeta(bytes, box, state, depth + 1);
    else if (box.type === 'uuid') cleanUuid(bytes, box, state);
    // Items stored elsewhere (or binary XML) are not read.
    else if (['iloc', 'iinf', 'iprp', 'idat', 'bxml'].includes(box.type)) return refuse();
    else wipe(bytes, box, state);
  }
}

// Nothing in user data is needed to play the file.
function cleanUdta(bytes: Uint8Array, udta: Box, state: State, depth = 0) {
  if (depth > 6) return refuse();
  for (const box of children(bytes, udta.data, udta.end)) {
    if (box.type === 'meta') cleanMeta(bytes, box, state, depth + 1);
    else {
      // XMP is read first, so that one that cannot be read refuses the file.
      if (box.type === 'XMP_') cleanXmpPayload(bytes.subarray(box.data, box.end), state);
      wipe(bytes, box, state);
    }
  }
}

// Boxes that may sit at any level; false when the box is something else.
function common(bytes: Uint8Array, box: Box, state: State): boolean {
  if (box.type === 'udta') cleanUdta(bytes, box, state);
  else if (box.type === 'meta') cleanMeta(bytes, box, state, 0);
  else if (box.type === 'uuid') cleanUuid(bytes, box, state);
  else if (box.type === 'free' || box.type === 'skip') zero(bytes, box.data, box.end, state);
  else return false;
  return true;
}

const find = (boxes: Box[], type: string) => boxes.find((box) => box.type === type);

// The keys of a `mebx` sample description name what each sample holds. True only when every
// one can be read and none is a location.
function harmlessMetadata(bytes: Uint8Array, stsd: Box): boolean {
  try {
    const count = u32(bytes, stsd.data + 4);
    const entries = children(bytes, stsd.data + 8, stsd.end);
    if (count === 0 || entries.length !== count) return false;
    return entries.every((entry) => {
      if (entry.type !== 'mebx') return false;
      const keys = find(children(bytes, entry.data + 8, entry.end), 'keys');
      if (!keys) return false;
      const all = children(bytes, keys.data, keys.end).filter((key) => key.type !== 'free');
      return (
        all.length > 0 &&
        all.every((key) => {
          const keyd = find(children(bytes, key.data, key.end), 'keyd');
          return keyd !== undefined && !LOCATION_KEY.test(ascii(bytes, keyd.data + 4, keyd.end));
        })
      );
    });
  } catch {
    return false;
  }
}

const MAX_SAMPLES = 5_000_000;

// Where the samples of a track lie in the file.
function sampleRanges(bytes: Uint8Array, minf: Box, stbl: Box[]): Range[] {
  // The samples must be in this file, not in one it points to.
  const dinf = find(children(bytes, minf.data, minf.end), 'dinf');
  const dref = dinf && find(children(bytes, dinf.data, dinf.end), 'dref');
  if (!dref) return refuse();
  if (!children(bytes, dref.data + 8, dref.end).every((entry) => u32(bytes, entry.data) & 1)) return refuse();

  const stsz = find(stbl, 'stsz');
  const stsc = find(stbl, 'stsc');
  const wide = find(stbl, 'co64');
  const offsets = wide ?? find(stbl, 'stco');
  if (!stsz || !stsc || !offsets) return refuse();
  const same = u32(bytes, stsz.data + 4);
  const samples = u32(bytes, stsz.data + 8);
  const chunks = u32(bytes, offsets.data + 4);
  const runs = u32(bytes, stsc.data + 4);
  if (samples > MAX_SAMPLES || chunks > MAX_SAMPLES || runs > MAX_SAMPLES) return refuse();
  const ranges: Range[] = [];
  let sample = 0;
  let run = 0;
  for (let chunk = 1; chunk <= chunks; chunk += 1) {
    while (run + 1 < runs && u32(bytes, stsc.data + 8 + (run + 1) * 12) <= chunk) run += 1;
    if (runs === 0 || u32(bytes, stsc.data + 8) !== 1) return refuse();
    const inChunk = u32(bytes, stsc.data + 8 + run * 12 + 4);
    if (inChunk > samples - sample) return refuse();
    let length = 0;
    for (let i = 0; i < inChunk; i += 1, sample += 1) length += same || u32(bytes, stsz.data + 12 + sample * 4);
    const from = wide ? u64(bytes, wide.data + 8 + (chunk - 1) * 8) : u32(bytes, offsets.data + 8 + (chunk - 1) * 4);
    if (length > 0) ranges.push({ from, to: from + length });
  }
  // Every sample must be accounted for.
  if (sample !== samples) return refuse();
  return ranges;
}

const PICTURE_AND_SOUND = ['vide', 'auxv', 'pict', 'soun', 'tmcd'];

function cleanTrak(bytes: Uint8Array, trak: Box, state: State) {
  const inner = children(bytes, trak.data, trak.end);
  for (const box of inner) {
    if (common(bytes, box, state) || ['tkhd', 'tref', 'edts', 'load', 'imap', 'tapt', 'clip', 'matt'].includes(box.type)) {
      continue;
    }
    if (box.type !== 'mdia') wipe(bytes, box, state);
  }
  const mdia = find(inner, 'mdia');
  if (!mdia) return refuse();
  const media = children(bytes, mdia.data, mdia.end);
  for (const box of media) {
    if (common(bytes, box, state) || ['mdhd', 'hdlr', 'elng', 'minf'].includes(box.type)) continue;
    wipe(bytes, box, state);
  }
  const hdlr = find(media, 'hdlr');
  const minf = find(media, 'minf');
  if (!hdlr || !minf || hdlr.end - hdlr.data < 12) return refuse();
  const handler = ascii(bytes, hdlr.data + 8, hdlr.data + 12);
  const info = children(bytes, minf.data, minf.end);
  info.forEach((box) => common(bytes, box, state));
  const table = find(info, 'stbl');
  const stbl = table ? children(bytes, table.data, table.end) : [];
  stbl.forEach((box) => common(bytes, box, state));

  const stsd = find(stbl, 'stsd');
  if (PICTURE_AND_SOUND.includes(handler) || (handler === 'meta' && stsd && harmlessMetadata(bytes, stsd))) {
    const tkhd = find(inner, 'tkhd');
    if (handler === 'vide' && tkhd && state.width === 0) {
      // Matrix, then width and height as 16.16 numbers, at the end of the box.
      const width = u32(bytes, tkhd.end - 8) >>> 16;
      const height = u32(bytes, tkhd.end - 4) >>> 16;
      const turned = u32(bytes, tkhd.end - 44) === 0 && u32(bytes, tkhd.end - 40) !== 0;
      state.width = turned ? height : width;
      state.height = turned ? width : height;
    }
    return;
  }
  state.dropped.push(...sampleRanges(bytes, minf, stbl));
  state.droppedTrack = true;
  wipe(bytes, trak, state);
}

// One whole top-level box, header included.
function cleanTop(bytes: Uint8Array, state: State) {
  const [top] = children(bytes, 0, bytes.length);
  if (!top) return refuse();
  if (top.type === 'moov') {
    for (const box of children(bytes, top.data, top.end)) {
      if (common(bytes, box, state)) continue;
      if (box.type === 'trak') cleanTrak(bytes, box, state);
      else if (box.type === 'mvhd') {
        const created = bytes[box.data] === 1 ? u64(bytes, box.data + 4) : u32(bytes, box.data + 4);
        state.createdAt = created;
      } else if (box.type === 'mvex') state.fragmented = true;
      else if (box.type === 'iods') continue;
      // Compressed metadata, and a dashcam's table of positions.
      else if (box.type === 'cmov' || box.type === 'gps ') return refuse();
      else wipe(bytes, box, state);
    }
  } else if (top.type === 'moof') {
    for (const box of children(bytes, top.data, top.end)) {
      if (common(bytes, box, state)) continue;
      if (box.type === 'traf') children(bytes, box.data, box.end).forEach((part) => common(bytes, part, state));
    }
  } else if (!common(bytes, top, state)) return refuse();
}

const SAMPLE_TABLES = ['stts', 'ctts', 'stsz', 'stsc', 'stco', 'co64', 'stss', 'sdtp', 'sbgp', 'sgpd'];

// The last check, over everything but the sample tables, whose numbers can look like anything.
function requireNoPosition(bytes: Uint8Array) {
  const rest = bytes.slice();
  const blank = (from: number, to: number, depth: number) => {
    if (depth > 8) return;
    for (const box of children(bytes, from, to)) {
      if (SAMPLE_TABLES.includes(box.type)) rest.fill(0, box.data, box.end);
      else if (['moov', 'trak', 'mdia', 'minf', 'stbl', 'moof', 'traf'].includes(box.type)) {
        blank(box.data, box.end, depth + 1);
      }
    }
  };
  blank(0, bytes.length, 0);
  if (holdsPosition(rest)) refuse();
}

// Cleans one metadata box and checks that a second look finds nothing left.
function cleanAndCheck(bytes: Uint8Array, state: State) {
  cleanTop(bytes, state);
  const again = bytes.slice();
  cleanTop(again, newState());
  if (again.some((byte, i) => byte !== bytes[i])) refuse();
  requireNoPosition(bytes);
}

async function read(file: Blob, from: number, to: number): Promise<Uint8Array<ArrayBuffer>> {
  try {
    return new Uint8Array(await file.slice(from, to).arrayBuffer());
  } catch {
    throw new UploadError('FILE');
  }
}

// Brands of ISO files that are pictures, or of formats the server does not take.
const NOT_VIDEO = /^(hei[cfmsx]|hev[cx]|mif1|msf1|avi[fs]|crx |3g)/;
const MAX_TOP_BOXES = 100_000;
const KEPT = ['ftyp', 'styp', 'sidx', 'ssix', 'mfra', 'pdin', 'prft', 'mdat'];
// Seconds from 1904-01-01 (the file's clock) to 1970-01-01.
const EPOCH_1904 = 2_082_844_800;

const ZEROS = new Uint8Array(64 * 1024);

function assemble(file: Blob, patches: Patch[], type: string): Blob {
  const parts: BlobPart[] = [];
  let at = 0;
  for (const patch of patches.sort((a, b) => a.at - b.at)) {
    if (patch.at < at) refuse();
    parts.push(file.slice(at, patch.at));
    if (patch.bytes) parts.push(patch.bytes);
    else {
      let left = patch.length;
      for (; left >= ZEROS.length; left -= ZEROS.length) parts.push(ZEROS);
      if (left > 0) parts.push(ZEROS.subarray(0, left));
    }
    at = patch.at + patch.length;
  }
  parts.push(file.slice(at));
  return new Blob(parts, { type });
}

// Throws UploadError: 'FILE' cannot be read, 'FORMAT' not an MP4 or MOV video, 'LOCATION' the
// location may still be in it.
export async function stripVideoLocation(file: Blob): Promise<StrippedVideo> {
  const start = await read(file, 0, 12);
  if (ascii(start, 4, 8) !== 'ftyp') throw new UploadError('FORMAT');
  const brand = ascii(start, 8, 12);
  if (NOT_VIDEO.test(brand)) throw new UploadError('FORMAT');
  const mimeType: VideoMimeType = brand === 'qt  ' ? 'video/quicktime' : 'video/mp4';

  const state = newState();
  const patches: Patch[] = [];
  const media: Range[] = [];
  let movies = 0;
  let count = 0;
  for (let at = 0; at < file.size; ) {
    const head = await read(file, at, at + 16);
    if (head.length < 8) {
      if (head.some((byte) => byte !== 0)) return refuse();
      break;
    }
    let size = u32(head, 0);
    let header = 8;
    if (size === 1) {
      size = u64(head, 8);
      header = 16;
    } else if (size === 0) size = file.size - at;
    const type = ascii(head, 4, 8);
    if (size < header || at + size > file.size || (count += 1) > MAX_TOP_BOXES) return refuse();
    const end = at + size;

    if (type === 'mdat') media.push({ from: at + header, to: end });
    else if (type === 'free' || type === 'skip' || type === 'wide') {
      if (size > header) patches.push({ at: at + header, length: size - header });
    } else if (['moov', 'moof', 'meta', 'udta', 'uuid'].includes(type) && size <= VIDEO_METADATA_MAX_BYTES) {
      if (type === 'moov' && (movies += 1) > 1) return refuse();
      if (type === 'moof') state.fragmented = true;
      const before = await read(file, at, end);
      const after = before.slice();
      cleanAndCheck(after, state);
      if (after.some((byte, i) => byte !== before[i])) patches.push({ at, length: size, bytes: after });
    } else if (!KEPT.includes(type)) {
      // Metadata too large to read is refused; anything unknown is emptied unread.
      if (['moov', 'moof', 'meta', 'udta'].includes(type)) return refuse();
      if (type === 'uuid' && hex(await read(file, at + header, at + header + 16)) === XMP_UUID) return refuse();
      patches.push({ at: at + 4, length: 4, bytes: new Uint8Array(FREE) });
      patches.push({ at: at + header, length: size - header });
      state.removed = true;
    }
    at = end;
  }
  if (movies !== 1) return refuse();
  // In a fragmented file the samples are listed elsewhere: a track cannot be dropped whole.
  if (state.droppedTrack && state.fragmented) return refuse();
  for (const range of state.dropped) {
    if (!media.some((box) => range.from >= box.from && range.to <= box.to)) return refuse();
    patches.push({ at: range.from, length: range.to - range.from });
  }

  const seconds = state.createdAt - EPOCH_1904;
  const takenAt = seconds > 0 && seconds * 1000 < Date.now() ? new Date(seconds * 1000).toISOString() : null;
  return {
    blob: assemble(file, patches, mimeType),
    mimeType,
    takenAt,
    width: state.width,
    height: state.height,
    removed: state.removed || state.dropped.length > 0,
  };
}
