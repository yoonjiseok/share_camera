// Test helpers: small MP4/MOV files built box by box. No decoder would show a picture.
import { join8, latin, utf8 } from './build';

export const u16 = (value: number) => [(value >> 8) & 0xff, value & 0xff];
export const u32 = (value: number) => [(value >>> 24) & 0xff, (value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff];
const u64 = (value: number) => [...u32(Math.floor(value / 2 ** 32)), ...u32(value >>> 0)];

type Part = Uint8Array | number[];

export const box = (type: string, ...parts: Part[]) => {
  const data = join8(...parts);
  return join8(u32(data.length + 8), latin(type), data);
};
// The same box with a 64-bit size.
export const wideBox = (type: string, ...parts: Part[]) => {
  const data = join8(...parts);
  return join8(u32(1), latin(type), u64(data.length + 16), data);
};

export const ftyp = (brand = 'isom') => box('ftyp', latin(brand), u32(0), latin(brand));
export const coordinates = '+37.5665+126.9780/';

export const xyz = (value = coordinates) => box('\xa9xyz', u16(value.length), u16(0x15c7), latin(value));
export const loci = () => box('loci', u32(0), u16(0), latin('Seoul\0'), [0], u32(0x007e9100), u32(0x00259100));

const hdlr = (handler: string) => box('hdlr', u32(0), latin('mhlr'), latin(handler), u32(0), u32(0), u32(0), [0]);

// A QuickTime metadata box: keys and their values.
export const quickTimeMeta = (entries: [string, string][]) =>
  box(
    'meta',
    hdlr('mdta'),
    box('keys', u32(0), u32(entries.length), ...entries.map(([key]) => box('mdta', latin(key)))),
    box(
      'ilst',
      ...entries.map(([, value], i) => {
        const data = box('data', u32(1), u32(0), utf8(value));
        return join8(u32(data.length + 8), u32(i + 1), data);
      }),
    ),
  );

export const XMP_ID = [0xbe, 0x7a, 0xcf, 0xcb, 0x97, 0xa9, 0x42, 0xe8, 0x9c, 0x71, 0x99, 0x94, 0x91, 0xe3, 0xaf, 0xac];

export const mvhd = (created = 0) => box('mvhd', u32(0), u32(created), u32(created), u32(1000), u32(1000), new Uint8Array(80));

const tkhd = (width: number, height: number) =>
  box(
    'tkhd',
    new Uint8Array(40),
    [...u32(0x10000), ...u32(0), ...u32(0), ...u32(0), ...u32(0x10000), ...u32(0), ...u32(0), ...u32(0), ...u32(0x40000000)],
    u32(width * 65536),
    u32(height * 65536),
  );

export type Track = {
  handler: string;
  // The sample description (a whole box).
  entry?: Uint8Array;
  // Sample sizes, all in one chunk at `offset`.
  sizes?: number[];
  offset?: number;
  // co64 instead of stco.
  wide?: boolean;
  extra?: Uint8Array[];
};

export const trak = ({ handler, entry = box('avc1', new Uint8Array(16)), sizes = [], offset = 0, wide, extra = [] }: Track) =>
  box(
    'trak',
    tkhd(640, 480),
    box(
      'mdia',
      box('mdhd', new Uint8Array(24)),
      hdlr(handler),
      box(
        'minf',
        box('dinf', box('dref', u32(0), u32(1), box('url ', u32(1)))),
        box(
          'stbl',
          box('stsd', u32(0), u32(1), entry),
          box('stsc', u32(0), u32(1), u32(1), u32(sizes.length), u32(1)),
          box('stsz', u32(0), u32(0), u32(sizes.length), ...sizes.map(u32)),
          wide ? box('co64', u32(0), u32(1), u64(offset)) : box('stco', u32(0), u32(1), u32(offset)),
        ),
      ),
    ),
    ...extra,
  );

// A `mebx` sample description naming these keys.
export const mebx = (...keys: string[]) =>
  box(
    'mebx',
    new Uint8Array(6),
    u16(1),
    box('keys', ...keys.map((key, i) => join8(u32(8 + 12 + key.length), u32(i + 1), box('keyd', latin('mdta'), latin(key))))),
  );
