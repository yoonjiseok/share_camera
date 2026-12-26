// Location written as text, in XMP packets and IPTC blocks. Values are overwritten with
// spaces, so nothing moves and the file keeps its size. Both functions change `bytes` in
// place and return null when the content cannot be read with certainty: the caller then
// refuses the file.

export type Cleaned = { removed: boolean } | null;

// Property names, without their namespace prefix, that say where a photo was taken.
const PLACE_NAME = /gps|latitude|longitude|altitude|location|country|province|worldregion|^(city|state|lat|lon|lng|long|ciadr.*)$/;

export const isPlaceName = (name: string) => PLACE_NAME.test(name.slice(name.lastIndexOf(':') + 1).toLowerCase());

// A packet as one character per UTF-8 byte or per UTF-16 code unit: the names that matter
// are ASCII, and a character position gives the byte position.
function decode(bytes: Uint8Array) {
  const [a, b, c, d] = bytes;
  // UTF-32 is not read.
  if ((a === 0 && b === 0) || (c === 0 && d === 0 && (a === 0xff || b === 0))) return null;
  const little = (a === 0xff && b === 0xfe) || (a === 0x3c && b === 0);
  const big = (a === 0xfe && b === 0xff) || (a === 0 && b === 0x3c);
  const width = little || big ? 2 : 1;
  const start = width === 2 ? (a === 0xfe || a === 0xff ? 2 : 0) : a === 0xef && b === 0xbb && c === 0xbf ? 3 : 0;
  if (width === 2 && (bytes.length - start) % 2 !== 0) return null;

  const units = new Uint16Array((bytes.length - start) / width);
  for (let i = 0; i < units.length; i += 1) {
    const at = start + i * width;
    units[i] = width === 1 ? bytes[at] : little ? bytes[at] | (bytes[at + 1] << 8) : (bytes[at] << 8) | bytes[at + 1];
  }
  let text = '';
  for (let i = 0; i < units.length; i += 8192) text += String.fromCharCode(...units.subarray(i, i + 8192));

  // Overwrites the characters from..to with spaces.
  const blank = (from: number, to: number) => {
    for (let i = from; i < to; i += 1) {
      const at = start + i * width;
      if (width === 1) bytes[at] = 0x20;
      else {
        bytes[at] = little ? 0x20 : 0;
        bytes[at + 1] = little ? 0 : 0x20;
      }
    }
  };
  return { text, blank };
}

const ATTRIBUTE = /\s+([^\s=/<>"']+)\s*=\s*(?:"([^"<]*)"|'([^'<]*)')/y;
const NAME = /[^\s=/<>"']+/y;
const BLANK = /^[\s\0]*$/;
// The start of a JPEG, PNG or WebP written as base64 (extended XMP can carry pictures).
const PICTURE = /^(\/9j\/|iVBOR|UklGR)/;

// `embeddedIsClean` looks inside a picture stored as base64 in the packet.
export function cleanXmp(bytes: Uint8Array, embeddedIsClean: (picture: Uint8Array) => boolean): Cleaned {
  const packet = decode(bytes);
  if (!packet) return null;
  const { text, blank } = packet;
  // Open elements; `place` is inherited by everything inside a place element.
  const open: { name: string; place: boolean }[] = [];
  let removed = false;
  let elements = 0;
  // Zero bytes belong in padding only; elsewhere the packet is in an encoding not understood.
  if (/\0[^\0\s]/.test(text)) return null;

  const value = (from: number, to: number, place: boolean) => {
    const raw = text.slice(from, to);
    if (BLANK.test(raw)) return true;
    if (place) {
      blank(from, to);
      removed = true;
      return true;
    }
    const compact = raw.replace(/&#x?[0-9a-fA-F]+;|\s/g, '');
    if (!PICTURE.test(compact)) return true;
    try {
      return embeddedIsClean(Uint8Array.from(atob(compact), (char) => char.charCodeAt(0)));
    } catch {
      return false;
    }
  };

  for (let at = 0; at < text.length; ) {
    const place = open.at(-1)?.place ?? false;
    if (text[at] !== '<') {
      const next = text.indexOf('<', at);
      const end = next < 0 ? text.length : next;
      if (open.length === 0 ? !BLANK.test(text.slice(at, end)) : !value(at, end, place)) return null;
      at = end;
    } else if (text.startsWith('<!--', at)) {
      const end = text.indexOf('-->', at + 4);
      if (end < 0) return null;
      // A comment may repeat the position, and nothing reads it.
      if (!BLANK.test(text.slice(at + 4, end))) blank(at + 4, end);
      at = end + 3;
    } else if (text.startsWith('<![CDATA[', at)) {
      const end = text.indexOf(']]>', at + 9);
      if (end < 0 || open.length === 0 || !value(at + 9, end, place)) return null;
      at = end + 3;
    } else if (text.startsWith('<?', at)) {
      const end = text.indexOf('?>', at + 2);
      if (end < 0) return null;
      if (!/^(xml|xpacket)[\s?]/.test(text.slice(at + 2, end + 1))) blank(at + 2, end);
      at = end + 2;
    } else if (text[at + 1] === '!') {
      // DOCTYPE and entity definitions can hide anything.
      return null;
    } else if (text[at + 1] === '/') {
      const end = text.indexOf('>', at);
      if (end < 0 || open.pop()?.name !== text.slice(at + 2, end).trimEnd()) return null;
      at = end + 1;
    } else {
      NAME.lastIndex = at + 1;
      const name = NAME.exec(text)?.[0];
      if (!name) return null;
      const inside = place || isPlaceName(name);
      elements += 1;
      at = NAME.lastIndex;
      for (;;) {
        ATTRIBUTE.lastIndex = at;
        const match = ATTRIBUTE.exec(text);
        if (!match) break;
        at = ATTRIBUTE.lastIndex;
        const [, key, double, single] = match;
        // Namespace declarations and the RDF syntax marker are structure, not content.
        if (key === 'xmlns' || key.startsWith('xmlns:') || key === 'rdf:parseType') continue;
        const length = (double ?? single).length;
        if (!value(at - 1 - length, at - 1, inside || isPlaceName(key))) return null;
      }
      while (/\s/.test(text[at] ?? '')) at += 1;
      if (text.startsWith('/>', at)) at += 2;
      else if (text[at] === '>') {
        open.push({ name, place: inside });
        at += 1;
      } else return null;
    }
  }
  return open.length === 0 && elements > 0 ? { removed } : null;
}

// IPTC-IIM record 2: location code and name, city, sublocation, province, country code, country.
const PLACE_DATASETS = [26, 27, 90, 92, 95, 100, 101];
const IPTC_RESOURCE = 0x0404;
const XMP_RESOURCE = 0x0424;

function cleanIptc(bytes: Uint8Array): Cleaned {
  let removed = false;
  for (let at = 0; at < bytes.length; ) {
    // Padding.
    if (bytes[at] === 0) {
      at += 1;
      continue;
    }
    if (bytes[at] !== 0x1c || at + 5 > bytes.length) return null;
    const length = (bytes[at + 3] << 8) | bytes[at + 4];
    // The extended length form is not read.
    if (length & 0x8000 || at + 5 + length > bytes.length) return null;
    if (bytes[at + 1] === 2 && PLACE_DATASETS.includes(bytes[at + 2])) {
      if (bytes.subarray(at + 5, at + 5 + length).some((byte) => byte !== 0x20)) removed = true;
      bytes.fill(0x20, at + 5, at + 5 + length);
    }
    at += 5 + length;
  }
  return { removed };
}

// The image resource blocks ("8BIM") of a Photoshop segment. `exif` and `xmp` clean the
// resources that hold those.
export function cleanPhotoshop(
  bytes: Uint8Array,
  xmp: (packet: Uint8Array) => Cleaned,
  exif: (tiff: Uint8Array) => Cleaned,
): Cleaned {
  let removed = false;
  for (let at = 0; at < bytes.length; ) {
    if (bytes[at] === 0) {
      at += 1;
      continue;
    }
    if (at + 12 > bytes.length || String.fromCharCode(...bytes.subarray(at, at + 4)) !== '8BIM') return null;
    const id = (bytes[at + 4] << 8) | bytes[at + 5];
    // A Pascal name, padded to an even length.
    const sizeAt = at + 6 + ((bytes[at + 6] + 2) & ~1);
    if (sizeAt + 4 > bytes.length) return null;
    const size = new DataView(bytes.buffer, bytes.byteOffset + sizeAt, 4).getUint32(0);
    const data = sizeAt + 4;
    if (data + size > bytes.length) return null;
    const content = bytes.subarray(data, data + size);
    const result =
      id === IPTC_RESOURCE
        ? cleanIptc(content)
        : id === XMP_RESOURCE
          ? xmp(content)
          : id === 0x0422 || id === 0x0423
            ? exif(content)
            : { removed: false };
    if (!result) return null;
    removed ||= result.removed;
    at = data + size + (size % 2);
  }
  return { removed };
}
