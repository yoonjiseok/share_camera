import { readFileSync } from 'node:fs';
import { join } from 'node:path';

import { parseExifDate, readTakenAt, removeGpsMetadata } from './exifGps';
import { detectFormat } from './imageFormat';

// Builds a minimal little-endian EXIF block: IFD0 with Make, a GPS pointer and Orientation,
// followed by a GPS directory with a latitude ref (inline) and a latitude (3 rationals, stored outside).
function exifBlock({ withGps }: { withGps: boolean }): Uint8Array {
  const tiff = new Uint8Array(200);
  const view = new DataView(tiff.buffer);
  const entry = (at: number, tag: number, type: number, count: number, value: number) => {
    view.setUint16(at, tag, true);
    view.setUint16(at + 2, type, true);
    view.setUint32(at + 4, count, true);
    view.setUint32(at + 8, value, true);
  };
  tiff.set([0x49, 0x49, 0x2a, 0x00]);
  view.setUint32(4, 8, true);
  const entries = withGps ? 3 : 2;
  view.setUint16(8, entries, true);
  let at = 10;
  entry(at, 0x010f, 2, 4, 0x00707041); // Make = "App\0", inline
  at += 12;
  if (withGps) {
    entry(at, 0x8825, 4, 1, 100); // GPS IFD at offset 100
    at += 12;
  }
  entry(at, 0x0112, 3, 1, 6); // Orientation = 6
  at += 12;
  view.setUint32(at, 0, true); // no next IFD
  if (withGps) {
    view.setUint16(100, 2, true);
    entry(102, 0x0001, 2, 2, 0x0000004e); // GPSLatitudeRef = "N"
    entry(114, 0x0002, 5, 3, 140); // GPSLatitude: 3 rationals at offset 140
    view.setUint32(126, 0, true);
    for (let i = 0; i < 24; i += 1) tiff[140 + i] = 0x25 + i;
  }
  return tiff;
}

function jpegWith(tiff: Uint8Array): Uint8Array {
  const head = [0xff, 0xd8, 0xff, 0xe1, 0x00, 0x00, 0x45, 0x78, 0x69, 0x66, 0x00, 0x00];
  const pixels = Array.from({ length: 64 }, (_, index) => (index * 7) % 251);
  return new Uint8Array([...head, ...tiff, 0xff, 0xda, ...pixels, 0xff, 0xd9]);
}

describe('removeGpsMetadata', () => {
  it('wipes the GPS directory and leaves every other byte alone', () => {
    const original = jpegWith(exifBlock({ withGps: true }));
    const bytes = original.slice();
    const tiff = 12;

    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(bytes.length).toBe(original.length);

    const view = new DataView(bytes.buffer);
    // IFD0 now has two entries: Make and Orientation; no GPS pointer.
    expect(view.getUint16(tiff + 8, true)).toBe(2);
    expect(view.getUint16(tiff + 10, true)).toBe(0x010f);
    expect(view.getUint16(tiff + 22, true)).toBe(0x0112);
    expect(view.getUint16(tiff + 22 + 8, true)).toBe(6);
    // The GPS directory and its values are zeroed.
    expect(Array.from(bytes.slice(tiff + 100, tiff + 130)).every((byte) => byte === 0)).toBe(true);
    expect(Array.from(bytes.slice(tiff + 140, tiff + 164)).every((byte) => byte === 0)).toBe(true);
    // Image data after the EXIF block is identical.
    expect(Array.from(bytes.slice(tiff + 200))).toEqual(Array.from(original.slice(tiff + 200)));

    // A second pass finds nothing left.
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: false });
  });

  it('leaves a file without GPS data byte-for-byte unchanged', () => {
    const original = jpegWith(exifBlock({ withGps: false }));
    const bytes = original.slice();
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: false });
    expect(Array.from(bytes)).toEqual(Array.from(original));
  });

  it('accepts a file with no EXIF block at all', () => {
    expect(removeGpsMetadata(new Uint8Array([0xff, 0xd8, 0xff, 0xda, 1, 2, 3, 0xff, 0xd9])).ok).toBe(true);
  });

  it('refuses a file whose GPS directory points outside the file', () => {
    const tiff = exifBlock({ withGps: true });
    new DataView(tiff.buffer).setUint32(10 + 12 + 8, 5_000, true);
    expect(removeGpsMetadata(jpegWith(tiff)).ok).toBe(false);
  });

  it('refuses a file that still names GPS coordinates in text metadata (XMP)', () => {
    const xmp = Array.from('<x:xmpmeta exif:GPSLatitude="37,33.9N"/>', (char) => char.charCodeAt(0));
    const bytes = new Uint8Array([...jpegWith(exifBlock({ withGps: false })), ...xmp]);
    expect(removeGpsMetadata(bytes).ok).toBe(false);
  });

  it('refuses an HEIC-style file that declares EXIF it cannot locate', () => {
    const text = (value: string) => Array.from(value, (char) => char.charCodeAt(0));
    const bytes = new Uint8Array([0, 0, 0, 24, ...text('ftypheic'), 0, 0, 0, 0, ...text('infe'), 0, 0, ...text('Exif'), 0, 0, 0, 0]);
    expect(removeGpsMetadata(bytes).ok).toBe(false);
  });
});

const text = (value: string) => Array.from(value, (char) => char.charCodeAt(0));
// Small files written by Apple's ImageIO with a GPS position (Seoul city hall), a capture
// time and orientation 6. They are not photos from a phone.
const fixture = (name: string) => new Uint8Array(readFileSync(join(__dirname, '__fixtures__', name)));

// True when a TIFF block still has a GPS directory pointer (tag 0x8825, either byte order).
const hasGpsPointer = (bytes: Uint8Array) => {
  const found = (pattern: number[]) => bytes.some((_, at) => pattern.every((byte, i) => bytes[at + i] === byte));
  return found([0x88, 0x25, 0x00, 0x04, 0, 0, 0, 1]) || found([0x25, 0x88, 0x04, 0x00, 1, 0, 0, 0]);
};

// The latitude 37.5665 as ImageIO stores it: degrees as a rational, big-endian.
const hasLatitudeDegrees = (bytes: Uint8Array) =>
  bytes.some((_, at) => [0, 0, 0, 37, 0, 0, 0, 1].every((byte, i) => bytes[at + i] === byte));

describe.each(['gps.jpg', 'gps.heic'])('ImageIO fixture %s', (name) => {
  it('has GPS data to begin with', () => {
    expect(hasGpsPointer(fixture(name))).toBe(true);
  });

  it('loses the GPS data and keeps its size', () => {
    const original = fixture(name);
    const bytes = original.slice();

    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(bytes.length).toBe(original.length);
    expect(hasGpsPointer(bytes)).toBe(false);
    expect(hasLatitudeDegrees(bytes)).toBe(false);
    // Only a small part of the file (the GPS entries) changed.
    expect(bytes.filter((byte, at) => byte !== original[at]).length).toBeLessThan(160);
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: false });
  });

  it('gives the capture time', () => {
    expect(readTakenAt(fixture(name))).toBe(new Date(2026, 11, 25, 14, 3, 59).toISOString());
  });
});

describe('PNG', () => {
  // Without the XMP text copy, only the eXIf chunk (a bare TIFF block) holds the position.
  const withoutXmp = () => {
    const bytes = fixture('gps.png');
    const view = new DataView(bytes.buffer);
    const parts: number[] = Array.from(bytes.subarray(0, 8));
    for (let at = 8; at < bytes.length; at += 12 + view.getUint32(at)) {
      const chunk = bytes.subarray(at, at + 12 + view.getUint32(at));
      if (String.fromCharCode(...chunk.subarray(4, 8)) !== 'iTXt') parts.push(...chunk);
    }
    return new Uint8Array(parts);
  };

  it('wipes the eXIf chunk and repairs its checksum', () => {
    const original = withoutXmp();
    const bytes = original.slice();

    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(bytes.length).toBe(original.length);
    expect(hasGpsPointer(bytes)).toBe(false);
    expect(hasLatitudeDegrees(bytes)).toBe(false);

    const view = new DataView(bytes.buffer);
    let checked = 0;
    for (let at = 8; at < bytes.length; at += 12 + view.getUint32(at)) {
      const end = at + 8 + view.getUint32(at);
      expect(view.getUint32(end)).toBe(crc32(bytes.subarray(at + 4, end)));
      checked += 1;
    }
    expect(checked).toBeGreaterThan(2);
  });

  it('refuses a truncated file', () => {
    expect(removeGpsMetadata(withoutXmp().slice(0, 100)).ok).toBe(false);
  });
});

function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit += 1) crc = crc & 1 ? 0xedb88320 ^ (crc >>> 1) : crc >>> 1;
  }
  return (crc ^ 0xffffffff) >>> 0;
}

describe('WebP', () => {
  const webp = (tiff: Uint8Array) => {
    const bytes = new Uint8Array([...text('RIFF'), 0, 0, 0, 0, ...text('WEBP'), ...text('EXIF'), 0, 0, 0, 0, ...tiff]);
    const view = new DataView(bytes.buffer);
    view.setUint32(4, bytes.length - 8, true);
    view.setUint32(16, tiff.length, true);
    return bytes;
  };

  it('wipes an EXIF chunk that holds a bare TIFF block', () => {
    const bytes = webp(exifBlock({ withGps: true }));
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(Array.from(bytes.slice(20 + 140, 20 + 164)).every((byte) => byte === 0)).toBe(true);
  });

  it('refuses an EXIF chunk it does not understand', () => {
    expect(removeGpsMetadata(webp(new Uint8Array(32).fill(7))).ok).toBe(false);
  });
});

describe('video appended to a photo', () => {
  const location = text('+37.5665+126.9780/');
  const atom = [0, 0, 0, 12 + location.length, 0xa9, ...text('xyz'), 0, location.length, 0x15, 0xc7, ...location];
  const motion = (extra: number[]) =>
    new Uint8Array([...jpegWith(exifBlock({ withGps: false })), 0, 0, 0, 12, ...text('ftypmp42'), ...extra]);

  it('wipes the location atom', () => {
    const bytes = motion(atom);
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(Buffer.from(bytes).includes('+37.5665')).toBe(false);
  });

  it('refuses other location atoms it does not rewrite', () => {
    expect(removeGpsMetadata(motion([0, 0, 0, 16, ...text('loci'), 0, 0, 0, 0, 0, 0, 0, 0])).ok).toBe(false);
  });
});

describe('HEIF with a movie box', () => {
  const u32 = (value: number) => [value >>> 24, (value >>> 16) & 255, (value >>> 8) & 255, value & 255];
  const box = (type: string, ...body: number[]) => [...u32(8 + body.length), ...text(type), ...body];
  const ftyp = (brand: string) => box('ftyp', ...text(brand), 0, 0, 0, 0);
  // A still picture: empty item tables, then the picture data.
  const still = (brand: string) => [
    ...ftyp(brand),
    ...box('meta', 0, 0, 0, 0, ...box('iinf', 0, 0, 0, 0, 0, 0), ...box('iloc', 0, 0, 0, 0, 0x44, 0, 0, 0)),
    ...box('mdat', 1, 2, 3, 4),
  ];
  const location = text('+37.5665+126.9780/');
  const coordinates = box('udta', ...box('\xa9xyz', 0, location.length, 0x15, 0xc7, ...location));
  const run = (bytes: number[]) => removeGpsMetadata(new Uint8Array(bytes));

  it('passes a plain still picture', () => {
    expect(run(still('heic'))).toEqual({ ok: true, removed: false });
  });

  it.each(['msf1', 'hevc', 'hevx', 'heic'])('refuses an image sequence (%s) with coordinates in moov', (brand) => {
    expect(run([...still(brand), ...box('moov', ...coordinates)]).ok).toBe(false);
  });

  it('refuses any top-level moov, also before meta, 64-bit, open-ended or truncated', () => {
    const [head, rest] = [still('msf1').slice(0, 16), still('msf1').slice(16)];
    expect(run([...head, ...box('moov'), ...rest]).ok).toBe(false);
    expect(run([...still('msf1'), ...u32(1), ...text('moov'), ...u32(0), ...u32(16)]).ok).toBe(false);
    expect(run([...still('msf1'), ...u32(0), ...text('moov'), ...coordinates]).ok).toBe(false);
    expect(run([...still('msf1'), ...u32(5000), ...text('moov')]).ok).toBe(false);
  });

  it('still wipes the location of a video appended to the picture, moov and all', () => {
    const bytes = new Uint8Array([...still('heic'), ...ftyp('mp42'), ...box('moov', ...coordinates)]);
    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
    expect(Buffer.from(bytes).includes('+37.5665')).toBe(false);
  });
});

describe('formats', () => {
  it('recognises the accepted image formats by their content', () => {
    expect(detectFormat(fixture('gps.jpg'))).toBe('jpeg');
    expect(detectFormat(fixture('gps.heic'))).toBe('heic');
    expect(detectFormat(fixture('gps.png'))).toBe('png');
    expect(detectFormat(new Uint8Array([...text('RIFF'), 0, 0, 0, 0, ...text('WEBP')]))).toBe('webp');
  });

  it('refuses anything else: video, GIF, TIFF, text', () => {
    for (const bytes of [
      [0, 0, 0, 24, ...text('ftypmp42'), 0, 0, 0, 0],
      [0, 0, 0, 20, ...text('ftypqt  '), 0, 0, 0, 0],
      text('GIF89a......'),
      [0x49, 0x49, 0x2a, 0, 8, 0, 0, 0, 0, 0, 0, 0],
      text('hello world!'),
    ]) {
      expect(removeGpsMetadata(new Uint8Array(bytes)).ok).toBe(false);
    }
  });

  it('reads EXIF capture times', () => {
    expect(parseExifDate('2026:12:25 14:03:59')).toBe(new Date(2026, 11, 25, 14, 3, 59).toISOString());
    expect(parseExifDate('0000:00:00 00:00:00')).toBeNull();
    expect(parseExifDate('not a date')).toBeNull();
    expect(parseExifDate(undefined)).toBeNull();
  });
});
