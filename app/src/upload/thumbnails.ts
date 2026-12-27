import { MAX_PREVIEW_BYTES, MAX_THUMB_BYTES, PREVIEW_EDGE, THUMB_EDGE } from '../constants';
import { UploadError } from './errors';

// Downscaled JPEG copies made in the browser. Call for one photo at a time: a decoded
// 12MP photo is about 50MB, and every bitmap, canvas and address is released at once.

export function fitWithin(width: number, height: number, edge: number) {
  const scale = Math.min(1, edge / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

type Decoded = { image: CanvasImageSource; width: number; height: number; release(): void };

// Both decoders apply the EXIF orientation. Rejects with 'DECODE' when the browser cannot
// open the format (HEIC outside Safari).
async function decode(blob: Blob): Promise<Decoded> {
  try {
    const bitmap = await createImageBitmap(blob, { imageOrientation: 'from-image' });
    return { image: bitmap, width: bitmap.width, height: bitmap.height, release: () => bitmap.close() };
  } catch {
    // Safari can show some formats in <img> that createImageBitmap refuses.
    const url = URL.createObjectURL(blob);
    try {
      const image = new Image();
      image.src = url;
      await image.decode();
      return {
        image,
        width: image.naturalWidth,
        height: image.naturalHeight,
        release: () => URL.revokeObjectURL(url),
      };
    } catch {
      URL.revokeObjectURL(url);
      throw new UploadError('DECODE');
    }
  }
}

function draw(source: CanvasImageSource, size: { width: number; height: number }): HTMLCanvasElement {
  const canvas = document.createElement('canvas');
  canvas.width = size.width;
  canvas.height = size.height;
  const context = canvas.getContext('2d');
  if (!context) throw new UploadError('DECODE');
  // JPEG has no transparency.
  context.fillStyle = '#FFFFFF';
  context.fillRect(0, 0, size.width, size.height);
  context.drawImage(source, 0, 0, size.width, size.height);
  return canvas;
}

async function toJpeg(canvas: HTMLCanvasElement, quality: number): Promise<Blob> {
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality));
  if (!blob) throw new UploadError('DECODE');
  return blob;
}

const release = (canvas: HTMLCanvasElement) => {
  canvas.width = 0;
  canvas.height = 0;
};

// Encodes at lower quality, then at a smaller size, until the result fits.
export async function encodeWithin(
  encode: (quality: number, scale: number) => Promise<Blob>,
  quality: number,
  maxBytes: number,
): Promise<Blob> {
  let scale = 1;
  for (;;) {
    const blob = await encode(quality, scale);
    if (blob.size <= maxBytes) return blob;
    if (quality > 0.5) quality = Math.max(0.5, quality - 0.15);
    else if (scale > 0.05) scale *= 0.7;
    else throw new UploadError('DECODE');
  }
}

const jpegWithin = (canvas: HTMLCanvasElement, quality: number, maxBytes: number) =>
  encodeWithin(
    async (q, scale) => {
      if (scale === 1) return toJpeg(canvas, q);
      const smaller = draw(canvas, fitWithin(canvas.width, canvas.height, Math.max(canvas.width, canvas.height) * scale));
      try {
        return await toJpeg(smaller, q);
      } finally {
        release(smaller);
      }
    },
    quality,
    maxBytes,
  );

// The two copies of a picture already decoded. `release` is called as soon as the large one
// is drawn.
export async function copiesOf(image: CanvasImageSource, width: number, height: number, release_?: () => void) {
  let preview: HTMLCanvasElement | null = null;
  let thumb: HTMLCanvasElement | null = null;
  try {
    preview = draw(image, fitWithin(width, height, PREVIEW_EDGE));
    release_?.();
    // The small copy is made from the large one, not from the original again.
    thumb = draw(preview, fitWithin(width, height, THUMB_EDGE));
    return {
      thumb: await jpegWithin(thumb, 0.7, MAX_THUMB_BYTES),
      preview: await jpegWithin(preview, 0.85, MAX_PREVIEW_BYTES),
    };
  } finally {
    if (preview) release(preview);
    if (thumb) release(thumb);
  }
}

export async function makeCopies(blob: Blob) {
  const source = await decode(blob);
  const { width, height } = source;
  try {
    return { ...(await copiesOf(source.image, width, height, source.release)), width, height };
  } finally {
    source.release();
  }
}

// Some browsers can leave a decode unanswered: after this long the photo counts as one
// that cannot be opened.
export const TILE_TIMEOUT_MS = 30_000;

async function drawTile(blob: Blob, edge: number): Promise<string | null> {
  try {
    const source = await decode(blob);
    const canvas = draw(source.image, fitWithin(source.width, source.height, edge));
    source.release();
    const tile = await toJpeg(canvas, 0.7);
    release(canvas);
    return URL.createObjectURL(tile);
  } catch {
    return null;
  }
}

// A small picture of a chosen file for the confirm screen; null when it cannot be opened.
// Always settles.
export function makeTile(blob: Blob, edge = 240): Promise<string | null> {
  return new Promise((resolve) => {
    let late = false;
    const timer = setTimeout(() => {
      late = true;
      resolve(null);
    }, TILE_TIMEOUT_MS);
    void drawTile(blob, edge).then((tile) => {
      clearTimeout(timer);
      if (!late) resolve(tile);
      else if (tile) URL.revokeObjectURL(tile);
    });
  });
}
