import { controlsDimmed, isQrDisplayPath, QR_CONTROLS, QR_PAD, qrLayout, quietZone, shortLink } from './qrDisplay';
import { roomQrDisplayPath } from './roomScreen';

it.each([
  [390, 844, 358, false],
  [844, 390, 318, true],
  [1920, 1080, 1008, true],
  [320, 568, 286, false],
  [768, 1024, 653, false],
])('sizes the code for a %ix%i window', (width, height, side, row) => {
  const layout = qrLayout(width, height);
  expect(layout).toMatchObject({ side, row });
  expect(layout.side).toBeLessThanOrEqual(width - QR_PAD * 2);
  expect(layout.side).toBeLessThanOrEqual(height - QR_CONTROLS - QR_PAD);
});

it('grows the text with the screen, within bounds', () => {
  expect(qrLayout(320, 568).scale).toBe(1);
  expect(qrLayout(1920, 1080).scale).toBe(2);
  expect(qrLayout(3840, 2160).scale).toBe(2);
});

it('keeps the code scannable in a window too small for it', () => {
  expect(qrLayout(200, 200).side).toBe(160);
});

it('leaves a quiet zone of four modules or more', () => {
  expect(quietZone(250)).toBe(40);
});

it('dims the controls only when idle and not focused', () => {
  expect(controlsDimmed({ idle: false, focused: false })).toBe(false);
  expect(controlsDimmed({ idle: true, focused: false })).toBe(true);
  expect(controlsDimmed({ idle: true, focused: true })).toBe(false);
});

it('knows its own address', () => {
  expect(isQrDisplayPath(roomQrDisplayPath('r'))).toBe(true);
  expect(isQrDisplayPath('/rooms/r')).toBe(false);
  expect(isQrDisplayPath('/rooms/r/members')).toBe(false);
});

it('shows the link without its scheme', () => {
  expect(shortLink('https://example.test/i/abc')).toBe('example.test/i/abc');
});
