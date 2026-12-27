import { join8, latin, packet, utf8 } from './__fixtures__/build';
import {
  box,
  coordinates,
  ftyp,
  loci,
  mebx,
  mvhd,
  quickTimeMeta,
  trak,
  u32,
  wideBox,
  XMP_ID,
  xyz,
} from './__fixtures__/video';
import { stripVideoLocation } from './stripVideoLocation';

const media = () => box('mdat', latin('PICTURE-AND-SOUND-DATA'));
const movie = (...parts: Uint8Array[]) => box('moov', mvhd(), trak({ handler: 'vide' }), ...parts);

const strip = (...parts: Uint8Array[]) => stripVideoLocation(new Blob([join8(...parts)]));
const bytesOf = async (blob: Blob) => new Uint8Array(await blob.arrayBuffer());
const textOf = async (blob: Blob) => String.fromCharCode(...(await bytesOf(blob)));
const refused = (promise: Promise<unknown>, code = 'LOCATION') => expect(promise).rejects.toMatchObject({ code });

// Stripped: same size, and nothing of the position left.
async function cleaned(...parts: Uint8Array[]) {
  const original = join8(...parts);
  const result = await stripVideoLocation(new Blob([original]));
  expect(result.blob.size).toBe(original.length);
  const text = await textOf(result.blob);
  expect(text).not.toContain('37.5665');
  expect(text).not.toContain('Seoul');
  expect(text).toContain('PICTURE-AND-SOUND-DATA');
  return { result, text };
}

describe('stripVideoLocation', () => {
  it('returns a clean file unchanged, with its type and picture size', async () => {
    const original = join8(ftyp(), media(), movie());
    const result = await stripVideoLocation(new Blob([original]));
    expect(result).toMatchObject({ mimeType: 'video/mp4', removed: false, width: 640, height: 480, takenAt: null });
    expect(await bytesOf(result.blob)).toEqual(original);
    expect(result.blob.type).toBe('video/mp4');
  });

  it('reads the capture time of a QuickTime file', async () => {
    const at = Date.UTC(2026, 11, 25, 5) / 1000 + 2_082_844_800;
    const result = await strip(ftyp('qt  '), box('moov', mvhd(at), trak({ handler: 'vide' })));
    expect(result).toMatchObject({ mimeType: 'video/quicktime', takenAt: '2026-12-25T05:00:00.000Z' });
  });

  it('wipes ©xyz and loci of user data, with moov after the media', async () => {
    const { result } = await cleaned(ftyp(), media(), movie(box('udta', xyz(), loci(), u32(0))));
    expect(result.removed).toBe(true);
  });

  it('handles moov before the media, and 64-bit box sizes', async () => {
    await cleaned(
      ftyp(),
      wideBox('moov', mvhd(), trak({ handler: 'vide' }), wideBox('udta', xyz())),
      wideBox('mdat', latin('PICTURE-AND-SOUND-DATA')),
    );
  });

  it('handles a last box that runs to the end of the file', async () => {
    const open = join8(u32(0), latin('mdat'), latin('PICTURE-AND-SOUND-DATA'));
    await cleaned(ftyp(), movie(box('udta', xyz())), open);
  });

  it('wipes QuickTime location keys and keeps the others', async () => {
    const meta = quickTimeMeta([
      ['com.apple.quicktime.location.ISO6709', coordinates],
      ['com.apple.quicktime.location.name', 'Seoul'],
      ['com.apple.quicktime.location.accuracy.horizontal', '4.7'],
      ['com.apple.quicktime.make', 'Apple'],
    ]);
    const { text } = await cleaned(ftyp('qt  '), media(), movie(meta));
    expect(text).toContain('Apple');
    expect(text).not.toContain('4.7');
  });

  it('wipes a position written under an unrelated key, and in a top-level meta', async () => {
    await cleaned(ftyp(), media(), movie(), quickTimeMeta([['com.android.capture.note', coordinates]]));
    await cleaned(ftyp(), media(), movie(box('udta', quickTimeMeta([['com.android.capture.x', coordinates]]))));
  });

  it('blanks the location of an XMP uuid box and of XMP_', async () => {
    const xmp = utf8(packet('<exif:GPSLatitude>37.5665N</exif:GPSLatitude><dc:title>party</dc:title>'));
    const { text } = await cleaned(ftyp(), media(), movie(), box('uuid', XMP_ID, xmp));
    expect(text).toContain('party');
    await cleaned(ftyp(), media(), movie(box('udta', box('XMP_', xmp))));
  });

  it('wipes unknown boxes, unknown uuid boxes and old data in free space', async () => {
    const old = latin(coordinates);
    await cleaned(ftyp(), box('free', old), media(), box('wxyz', old), movie(box('free', old), box('abcd', old)));
    await cleaned(ftyp(), media(), movie(), box('uuid', new Uint8Array(16), old));
    await cleaned(ftyp(), media(), box('moof', box('traf', box('udta', xyz()))), movie());
  });

  it('keeps a metadata track that names no location', async () => {
    const original = join8(
      ftyp('qt  '),
      media(),
      box('moov', mvhd(), trak({ handler: 'meta', entry: mebx('com.apple.quicktime.video-orientation') })),
    );
    expect(await bytesOf((await stripVideoLocation(new Blob([original]))).blob)).toEqual(original);
  });

  it.each([
    ['a mebx track with location keys', 'meta', mebx('com.apple.quicktime.location.ISO6709')],
    ['a GoPro track', 'meta', box('gpmd', new Uint8Array(8))],
    ['an Android motion track', 'camm', box('camm', new Uint8Array(8))],
    ['a subtitle track', 'sbtl', box('tx3g', new Uint8Array(8))],
  ])('drops %s and zeroes its samples', async (_, handler, entry) => {
    for (const wide of [false, true]) {
      const head = ftyp('qt  ');
      const data = box('mdat', latin('PICTURE-AND-SOUND-DATA'), latin(coordinates), latin('Seoul'));
      const offset = head.length + 8 + 'PICTURE-AND-SOUND-DATA'.length;
      const track = trak({ handler, entry, sizes: [coordinates.length, 'Seoul'.length], offset, wide });
      const { result } = await cleaned(head, data, box('moov', mvhd(), trak({ handler: 'vide' }), track));
      expect(result.removed).toBe(true);
    }
  });

  it('refuses a track to drop whose samples are not in the media data', async () => {
    const track = trak({ handler: 'camm', sizes: [20], offset: 100_000 });
    await refused(strip(ftyp(), media(), box('moov', mvhd(), track)));
  });

  it('refuses to drop a track from a fragmented file', async () => {
    const track = trak({ handler: 'camm' });
    await refused(strip(ftyp(), media(), box('moov', mvhd(), track, box('mvex'))));
  });

  it.each<[string, Uint8Array[]]>([
    ['no moov', [media()]],
    ['two moov boxes', [movie(), movie()]],
    ['a box longer than the file', [movie(), join8(u32(500), latin('mdat'))]],
    ['a size that does not add up inside moov', [box('moov', join8(u32(500), latin('udta')))]],
    ['compressed metadata', [movie(box('cmov', new Uint8Array(4)))]],
    ["a dashcam's position table", [movie(box('gps ', new Uint8Array(8)))]],
    ['metadata items stored elsewhere', [movie(box('meta', u32(0), box('hdlr', new Uint8Array(24)), box('iloc', u32(0))))]],
    ['XMP that cannot be read', [movie(), box('uuid', XMP_ID, latin('<!DOCTYPE x>'))]],
    ['coordinates where no carrier is known', [box('moov', mvhd(), box('trak', box('tkhd', latin(coordinates)), box('mdia', box('mdhd', new Uint8Array(4)))))]],
  ])('refuses %s', async (_, parts) => {
    await refused(strip(ftyp(), ...parts));
  });

  it('refuses metadata too large to read', async () => {
    const huge = 65 * 1024 * 1024;
    const file = new Blob([ftyp(), join8(u32(huge), latin('moov')), new Uint8Array(huge - 8)]);
    await refused(stripVideoLocation(file));
  });

  it('refuses what is not an MP4 or MOV video', async () => {
    await refused(strip(latin('RIFF....WEBP')), 'FORMAT');
    await refused(strip(ftyp('heic'), movie()), 'FORMAT');
    await refused(strip(ftyp('3gp4'), movie()), 'FORMAT');
  });

  it('never reads the media', async () => {
    const file = new Blob([join8(ftyp(), box('mdat', new Uint8Array(100_000)), movie(box('udta', xyz())))]);
    const slice = file.slice.bind(file);
    const read: number[] = [];
    file.slice = (from = 0, to = file.size, type?: string) => {
      const part = slice(from, to, type);
      const load = part.arrayBuffer.bind(part);
      part.arrayBuffer = () => (read.push(part.size), load());
      return part;
    };
    await stripVideoLocation(file);
    expect(Math.max(...read)).toBeLessThan(10_000);
  });
});
