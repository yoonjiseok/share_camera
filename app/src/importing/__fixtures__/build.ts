// Test helpers: image containers with metadata, built byte by byte. The JPEG and PNG bases are
// the ImageIO files next to this one; WebP and HEIF are synthetic (no image a decoder would show).
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

export const fixture = (name: string) => new Uint8Array(readFileSync(join(__dirname, name)));

export const latin = (value: string) => Uint8Array.from(value, (char) => char.charCodeAt(0));
export const utf8 = (value: string) => new Uint8Array(Buffer.from(value, 'utf8'));
export const utf16 = (value: string, big = false) => {
  const bytes = new Uint8Array(Buffer.from(`\ufeff${value}`, 'utf16le'));
  if (big) for (let i = 0; i < bytes.length; i += 2) [bytes[i], bytes[i + 1]] = [bytes[i + 1], bytes[i]];
  return bytes;
};

export const join8 = (...parts: (Uint8Array | number[])[]) => {
  const out = new Uint8Array(parts.reduce((sum, part) => sum + part.length, 0));
  let at = 0;
  for (const part of parts) {
    out.set(part, at);
    at += part.length;
  }
  return out;
};

const u16 = (value: number) => [(value >> 8) & 0xff, value & 0xff];
const u32 = (value: number) => [(value >>> 24) & 0xff, (value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff];
const u32le = (value: number) => u32(value).reverse();

// ---- XMP

export const packet = (body: string, attributes = '') =>
  `<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>\n<x:xmpmeta xmlns:x="adobe:ns:meta/">` +
  `<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about="" ${attributes}>` +
  `${body}</rdf:Description></rdf:RDF></x:xmpmeta>\n   \n<?xpacket end="w"?>`;

// ---- JPEG

export const segment = (marker: number, payload: Uint8Array) =>
  join8([0xff, marker, ...u16(payload.length + 2)], payload);

// The ImageIO JPEG with segments inserted after its start marker.
export const jpeg = (...segments: Uint8Array[]) => {
  const base = fixture('gps.jpg');
  return join8(base.subarray(0, 2), ...segments, base.subarray(2));
};

export const xmpSegment = (xmp: Uint8Array) => segment(0xe1, join8(latin('http://ns.adobe.com/xap/1.0/\0'), xmp));

export const extendedXmpSegments = (xmp: Uint8Array, pieces = 2) => {
  const guid = latin('0123456789ABCDEF0123456789ABCDEF');
  const size = Math.ceil(xmp.length / pieces);
  return Array.from({ length: pieces }, (_, i) =>
    segment(
      0xe1,
      join8(
        latin('http://ns.adobe.com/xmp/extension/\0'),
        guid,
        u32(xmp.length),
        u32(i * size),
        xmp.subarray(i * size, (i + 1) * size),
      ),
    ),
  );
};

export const dataset = (record: number, id: number, value: string) =>
  join8([0x1c, record, id, ...u16(utf8(value).length)], utf8(value));

export const resource = (id: number, data: Uint8Array) =>
  join8(latin('8BIM'), u16(id), [0, 0], u32(data.length), data, data.length % 2 ? [0] : []);

export const photoshopSegment = (...resources: Uint8Array[]) =>
  segment(0xed, join8(latin('Photoshop 3.0\0'), ...resources));

// ---- PNG

export function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit += 1) crc = crc & 1 ? 0xedb88320 ^ (crc >>> 1) : crc >>> 1;
  }
  return (crc ^ 0xffffffff) >>> 0;
}

export const chunk = (type: string, data: Uint8Array) => {
  const body = join8(latin(type), data);
  return join8(u32(data.length), body, u32(crc32(body)));
};

export const pngChunks = (bytes: Uint8Array) => {
  const view = new DataView(bytes.buffer, bytes.byteOffset);
  const list: { type: string; all: Uint8Array }[] = [];
  for (let at = 8; at < bytes.length; at += 12 + view.getUint32(at)) {
    const all = bytes.subarray(at, at + 12 + view.getUint32(at));
    list.push({ type: String.fromCharCode(...all.subarray(4, 8)), all });
  }
  return list;
};

// The ImageIO PNG without its own metadata chunks, with the given ones after IHDR.
export const png = (...chunks: Uint8Array[]) => {
  const base = fixture('gps.png');
  const rest = pngChunks(base).filter((entry) => !['iTXt', 'eXIf', 'tEXt', 'zTXt'].includes(entry.type));
  return join8(base.subarray(0, 8), rest[0].all, ...chunks, ...rest.slice(1).map((entry) => entry.all));
};

export const itxt = (keyword: string, text: Uint8Array, compressed = 0) =>
  chunk('iTXt', join8(latin(`${keyword}\0`), [compressed, 0, 0, 0], text));
export const textChunk = (keyword: string, text: Uint8Array) => chunk('tEXt', join8(latin(`${keyword}\0`), text));
export const ztxt = (keyword: string) => chunk('zTXt', join8(latin(`${keyword}\0`), [0, 0x78, 0x9c, 3, 0, 0, 0, 0, 1]));

// ---- WebP

export const webp = (...chunks: [string, Uint8Array][]) => {
  const body = join8(
    latin('WEBP'),
    ...chunks.map(([type, data]) => join8(latin(type), u32le(data.length), data, data.length % 2 ? [0] : [])),
  );
  return join8(latin('RIFF'), u32le(body.length), body);
};

// ---- HEIF

const box = (type: string, ...parts: (Uint8Array | number[])[]) => {
  const data = join8(...parts);
  return join8(u32(data.length + 8), latin(type), data);
};

export type HeifItem = { type: 'Exif' | 'mime'; data: Uint8Array; contentType?: string; encoding?: string };

// ftyp, meta (iinf + iloc) and the item data in an mdat.
export const heif = (items: HeifItem[], { iloc = true } = {}) => {
  const ftyp = box('ftyp', latin('heic'), u32(0), latin('mif1heic'));
  const build = (start: number) => {
    const entries = items.map((item, i) =>
      box(
        'infe',
        [2, 0, 0, 0],
        u16(i + 1),
        u16(0),
        latin(item.type),
        [0],
        item.type === 'mime' ? latin(`${item.contentType ?? 'application/rdf+xml'}\0${item.encoding ? `${item.encoding}\0` : ''}`) : [],
      ),
    );
    let offset = start;
    const places = items.map((item, i) => {
      const entry = join8(u16(i + 1), u16(0), u16(1), u32(offset), u32(item.data.length));
      offset += item.data.length;
      return entry;
    });
    return box(
      'meta',
      u32(0),
      box('iinf', u32(0), u16(items.length), ...entries),
      iloc ? box('iloc', u32(0), [0x44, 0x00], u16(items.length), ...places) : [],
    );
  };
  const start = ftyp.length + build(0).length + 8;
  return join8(ftyp, build(start), box('mdat', ...items.map((item) => item.data)));
};
