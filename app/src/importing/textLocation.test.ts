// Location written as text: XMP and IPTC, in every container.
import {
  chunk,
  dataset,
  extendedXmpSegments,
  fixture,
  heif,
  itxt,
  join8,
  jpeg,
  latin,
  packet,
  photoshopSegment,
  png,
  pngChunks,
  crc32,
  resource,
  textChunk,
  utf16,
  utf8,
  webp,
  xmpSegment,
  ztxt,
} from './__fixtures__/build';
import { removeGpsMetadata } from './exifGps';

const DJI = 'xmlns:drone-dji="http://www.dji.com/drone-dji/1.0/"';
const PLACE =
  'xmlns:photoshop="http://ns.adobe.com/photoshop/1.0/" xmlns:Iptc4xmpCore="http://iptc.org/std/Iptc4xmpCore/1.0/xmlns/" xmlns:Iptc4xmpExt="http://iptc.org/std/Iptc4xmpExt/2008-02-29/"';

// [what, XMP packet, strings that must be gone]
const CASES: [string, string, string[]][] = [
  ['DJI GpsLatitude in mixed case', packet('', `${DJI} drone-dji:GpsLatitude="+37.5665"`), ['+37.5665']],
  ['DJI Latitude', packet('', `${DJI} drone-dji:Latitude="+37.5665" drone-dji:Longitude='+126.9780'`), ['37.5665', '126.9780']],
  [
    'city and location',
    packet('<Iptc4xmpCore:Location>Gwanghwamun</Iptc4xmpCore:Location>', `${PLACE} photoshop:City="Seoul"`),
    ['Seoul', 'Gwanghwamun'],
  ],
  [
    'place elements and nested LocationShown',
    packet(
      '<photoshop:State>Gyeonggi</photoshop:State><photoshop:Country>Korea</photoshop:Country>' +
        '<Iptc4xmpCore:CountryCode>KOR</Iptc4xmpCore:CountryCode>' +
        '<Iptc4xmpExt:LocationShown><rdf:Bag><rdf:li rdf:parseType="Resource"><Iptc4xmpExt:Sublocation>Jongno</Iptc4xmpExt:Sublocation>' +
        '<Iptc4xmpExt:WorldRegion>Asia</Iptc4xmpExt:WorldRegion></rdf:li></rdf:Bag></Iptc4xmpExt:LocationShown>' +
        '<Iptc4xmpExt:LocationCreated><rdf:Bag><rdf:li Iptc4xmpExt:City="Busan"/></rdf:Bag></Iptc4xmpExt:LocationCreated>',
      PLACE,
    ),
    ['Gyeonggi', 'Korea', 'KOR', 'Jongno', 'Asia', 'Busan'],
  ],
  [
    'an unknown prefix, altitude and CDATA',
    packet(
      '<zz:GPSPosition><![CDATA[37.5665 126.9780]]></zz:GPSPosition><!-- at 37.5665 -->',
      'xmlns:zz="urn:zz" zz:AbsoluteAltitude="+38.1"',
    ),
    ['37.5665', '126.9780', '+38.1'],
  ],
];

const XMP = 'XML:com.adobe.xmp';
const CONTAINERS: [string, (xmp: Uint8Array) => Uint8Array][] = [
  ['JPEG', (xmp) => jpeg(xmpSegment(xmp))],
  ['JPEG extended XMP', (xmp) => jpeg(...extendedXmpSegments(xmp, 3))],
  ['PNG iTXt', (xmp) => png(itxt(XMP, xmp))],
  ['PNG tEXt', (xmp) => png(textChunk(XMP, xmp))],
  ['WebP', (xmp) => webp(['VP8 ', new Uint8Array(10).fill(9)], ['XMP ', xmp])],
  ['HEIC', (xmp) => heif([{ type: 'mime', data: xmp }])],
];

const has = (bytes: Uint8Array, word: string) =>
  [utf8(word), utf16(word).subarray(2), utf16(word, true).subarray(2)].some((pattern) =>
    Buffer.from(bytes).includes(Buffer.from(pattern)),
  );

const changed = (a: Uint8Array, b: Uint8Array) => a.reduce<number[]>((list, byte, i) => (byte === b[i] ? list : [...list, i]), []);

describe.each(CONTAINERS)('%s XMP', (_container, build) => {
  it.each(CASES)('blanks %s and nothing else', (_what, xmp, gone) => {
    const original = build(utf8(xmp));
    const bytes = original.slice();

    const result = removeGpsMetadata(bytes);

    expect(result.ok).toBe(true);
    expect(bytes.length).toBe(original.length);
    for (const word of gone) expect(has(bytes, word)).toBe(false);
  });

  it('leaves a packet without location byte-identical', () => {
    const clean = build(utf8(packet('<dc:format>image/jpeg</dc:format>', 'xmlns:dc="http://purl.org/dc/elements/1.1/"')));
    // The JPEG base has its own EXIF GPS, which is wiped first.
    removeGpsMetadata(clean);
    const bytes = clean.slice();

    expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: false });
    expect(bytes).toEqual(clean);
  });
});

it('changes only the blanked values in a file', () => {
  const xmp = packet('', `${DJI} drone-dji:GpsLatitude="+37.5665"`);
  const base = jpeg(xmpSegment(utf8(xmp)));
  removeGpsMetadata(base);
  // The same file with the value already spaces is what cleaning must produce.
  const original = jpeg(xmpSegment(utf8(xmp)));
  const expected = jpeg(xmpSegment(utf8(xmp.replace('+37.5665', '        '))));
  removeGpsMetadata(expected);

  const bytes = original.slice();
  removeGpsMetadata(bytes);

  expect(bytes).toEqual(expected);
  expect(changed(bytes, original).length).toBeGreaterThan(0);
});

it.each([false, true])('blanks a UTF-16 packet (big-endian: %s)', (big) => {
  const bytes = jpeg(xmpSegment(utf16(packet('', `${PLACE} photoshop:City="Seoul"`), big)));
  expect(removeGpsMetadata(bytes).ok).toBe(true);
  expect(has(bytes, 'Seoul')).toBe(false);
});

it('keeps PNG checksums right after blanking', () => {
  const bytes = png(itxt(XMP, utf8(packet('', `${PLACE} photoshop:City="Seoul"`))), textChunk('Location', latin('Seoul')));
  expect(removeGpsMetadata(bytes).ok).toBe(true);
  expect(has(bytes, 'Seoul')).toBe(false);
  for (const { all } of pngChunks(bytes)) {
    const view = new DataView(all.buffer, all.byteOffset, all.length);
    expect(view.getUint32(all.length - 4)).toBe(crc32(all.subarray(4, all.length - 4)));
  }
});

it('cleans the ImageIO PNG, whose position is also XMP text', () => {
  const original = fixture('gps.png');
  const bytes = original.slice();
  expect(removeGpsMetadata(bytes)).toEqual({ ok: true, removed: true });
  expect(bytes.length).toBe(original.length);
  expect(Buffer.from(bytes).toString('latin1')).not.toMatch(/>\s*37,|>\s*126,/);
  // Image data is untouched.
  const data = (list: Uint8Array) => pngChunks(list).filter((c) => c.type === 'IDAT').map((c) => Array.from(c.all));
  expect(data(bytes)).toEqual(data(original));
});

describe('IPTC', () => {
  const places: [number, string][] = [
    [26, 'KOR'],
    [27, 'Palace'],
    [90, 'Seoul'],
    [92, 'Gwanghwamun'],
    [95, 'Gyeonggi'],
    [100, 'KOR'],
    [101, 'Korea'],
  ];

  it('blanks the place datasets in place and keeps the caption', () => {
    const block = join8(dataset(2, 120, 'our caption'), ...places.map(([id, value]) => dataset(2, id, value)));
    const original = jpeg(photoshopSegment(resource(0x0404, block)));
    const bytes = original.slice();

    expect(removeGpsMetadata(bytes).ok).toBe(true);
    expect(bytes.length).toBe(original.length);
    for (const [, value] of places) expect(has(bytes, value)).toBe(false);
    expect(has(bytes, 'our caption')).toBe(true);
  });

  it('reads a block split over two segments', () => {
    const block = resource(0x0404, dataset(2, 90, 'Seoul'));
    const bytes = jpeg(photoshopSegment(block.subarray(0, 16)), photoshopSegment(block.subarray(16)));
    expect(removeGpsMetadata(bytes).ok).toBe(true);
    expect(has(bytes, 'Se')).toBe(false);
  });

  it.each([
    ['an unknown resource signature', latin('XXXXsomething Seoul')],
    ['a dataset that runs over the block', resource(0x0404, new Uint8Array([0x1c, 2, 90, 0, 50, 83]))],
    ['bytes that are not datasets', resource(0x0404, latin('Seoul'))],
    ['a resource longer than the segment', join8(latin('8BIM'), [4, 4, 0, 0, 0, 0, 1, 0])],
  ])('refuses %s', (_what, data) => {
    expect(removeGpsMetadata(jpeg(photoshopSegment(data))).ok).toBe(false);
  });
});

describe('refused because it cannot be inspected', () => {
  const clean = utf8(packet(''));
  it.each([
    ['XML that is not well formed', jpeg(xmpSegment(utf8(packet('<a:City>Seoul'))))],
    ['a packet with a DOCTYPE', jpeg(xmpSegment(utf8('<!DOCTYPE x [<!ENTITY a "Seoul">]>' + packet(''))))],
    ['XMP outside any known place', join8(jpeg(), utf8(packet('', 'x:City="Seoul"')))],
    ['UTF-16 XMP outside any known place', join8(jpeg(), utf16(packet('', 'x:City="Seoul"')))],
    ['extended XMP with a missing piece', jpeg(extendedXmpSegments(utf8(packet('')), 3)[0])],
    ['compressed PNG XMP', png(itxt(XMP, clean, 1))],
    ['any compressed PNG text', png(ztxt('Comment'))],
    ['XMP in an unknown PNG chunk', png(chunk('vpAg', clean))],
    ['a HEIC without readable item tables', heif([{ type: 'Exif', data: join8([0, 0, 0, 6], latin('Exif\0\0'), [0x4d, 0x4d, 0, 0x2a, 0, 0, 0, 8, 0, 0, 0, 0, 0, 0]) }], { iloc: false })],
    ['gzip-encoded HEIC metadata', heif([{ type: 'mime', data: new Uint8Array(20), encoding: 'gzip' }])],
    ['br-encoded HEIC metadata', heif([{ type: 'mime', data: new Uint8Array(20), encoding: 'br' }])],
    ['HEIC text metadata of another type', heif([{ type: 'mime', data: latin('Seoul'), contentType: 'text/plain' }])],
  ])('%s', (_what, bytes) => {
    expect(removeGpsMetadata(bytes).ok).toBe(false);
  });

  it('a picture with a position embedded as base64', () => {
    const inner = Buffer.from(fixture('gps.jpg')).toString('base64');
    const xmp = packet('', `xmlns:GImage="http://ns.google.com/photos/1.0/image/" GImage:Data="${inner}"`);
    expect(removeGpsMetadata(jpeg(...extendedXmpSegments(utf8(xmp), 2))).ok).toBe(false);
  });
});

it('does not take a UTF-16 packet for an 8-bit one (no BOM, leading space)', () => {
  const xmp = utf16(' ' + packet('', `${PLACE} photoshop:City="Seoul"`)).subarray(2);
  const bytes = jpeg(xmpSegment(xmp));
  const result = removeGpsMetadata(bytes);
  expect(result.ok && has(bytes, 'Seoul')).toBe(false);
});

it('blanks a processing instruction that is not part of the packet framing', () => {
  const bytes = jpeg(xmpSegment(utf8(packet('<?note Seoul?>'))));
  expect(removeGpsMetadata(bytes).ok).toBe(true);
  expect(has(bytes, 'Seoul')).toBe(false);
});
