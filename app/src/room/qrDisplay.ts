// Sizing and small rules of the QR display page (/rooms/{id}/qr). No browser access here.

export const isQrDisplayPath = (pathname: string) => /^\/rooms\/[^/]+\/qr\/?$/.test(pathname);

export const QR_PAD = 16;
// The corner the controls sit in: kept free of the code and the text.
export const QR_CONTROLS = 56;
// Room for the text under the code, and the text column beside it, at scale 1.
const TEXT_HEIGHT = 210;
const TEXT_COLUMN = 240;
const MIN_SIDE = 160;

export type QrLayout = {
  // Side of the square, its quiet zone included.
  side: number;
  // Text beside the code instead of around it.
  row: boolean;
  // Text grows with the screen, so that it reads from a distance.
  scale: number;
};

export function qrLayout(width: number, height: number): QrLayout {
  const scale = Math.min(2, Math.max(1, Math.min(width, height) / 540));
  const free = height - QR_CONTROLS - QR_PAD;
  const stacked = Math.min(width - QR_PAD * 2, free - TEXT_HEIGHT * scale);
  const beside = width > height ? Math.min(free, width - TEXT_COLUMN * scale - QR_PAD * 3) : 0;
  const row = beside > stacked;
  return { side: Math.max(MIN_SIDE, Math.floor(row ? beside : stacked)), row, scale };
}

// Four modules of white around the code, in the units of the library's `size`: it widens the
// viewBox by the zone and still draws `size` wide, so `size` is the whole square. A link's
// code has at least 25 modules, so this is never less than four of them.
export const quietZone = (side: number) => (side * 4) / 25;

export const CONTROLS_IDLE_MS = 4000;

// The corner controls fade when nothing happens, never while the keyboard is on them.
export const controlsDimmed = ({ idle, focused }: { idle: boolean; focused: boolean }) => idle && !focused;

// The link as people type it.
export const shortLink = (url: string) => url.replace(/^https?:\/\//, '');
