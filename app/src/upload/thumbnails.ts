import { PREVIEW_EDGE, THUMB_EDGE } from '../constants';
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

export async function makeCopies(blob: Blob) {
  const source = await decode(blob);
  const { width, height } = source;
  let preview: HTMLCanvasElement | null = null;
  let thumb: HTMLCanvasElement | null = null;
  try {
    preview = draw(source.image, fitWithin(width, height, PREVIEW_EDGE));
    source.release();
    // The small copy is made from the large one, not from the original again.
    thumb = draw(preview, fitWithin(width, height, THUMB_EDGE));
    return { thumb: await toJpeg(thumb, 0.7), preview: await toJpeg(preview, 0.85), width, height };
  } finally {
    source.release();
    if (preview) release(preview);
    if (thumb) release(thumb);
  }
}

// A small picture of a chosen file for the confirm screen; null when it cannot be opened.
export async function makeTile(blob: Blob, edge = 240): Promise<string | null> {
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
