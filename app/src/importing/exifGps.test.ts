import { isInWindow, mimeTypeOf, parseExifDate } from './candidates';
import { removeGpsMetadata } from './exifGps';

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

describe('import candidates', () => {
  const window = { from: new Date('2026-12-25T09:00:00Z'), to: new Date('2026-12-25T12:00:00Z') };

  it('marks photos taken during the gathering', () => {
    expect(isInWindow('2026-12-25T10:30:00Z', window)).toBe(true);
    expect(isInWindow('2026-12-25T08:59:59Z', window)).toBe(false);
    expect(isInWindow('2026-12-25T12:00:01Z', window)).toBe(false);
  });

  it('treats a photo without a capture time as outside the gathering', () => {
    expect(isInWindow(null, window)).toBe(false);
  });

  it('reads EXIF capture times', () => {
    expect(parseExifDate('2026:12:25 14:03:59')).toBe(new Date(2026, 11, 25, 14, 3, 59).toISOString());
    expect(parseExifDate('not a date')).toBeNull();
    expect(parseExifDate(undefined)).toBeNull();
  });

  it('names the upload type after the file', () => {
    expect(mimeTypeOf('IMG_0012.HEIC')).toBe('image/heic');
    expect(mimeTypeOf('photo.jpg')).toBe('image/jpeg');
    expect(mimeTypeOf('blob')).toBe('image/jpeg');
  });
});
