import { PREVIEW_EDGE, VIDEO_POSTER_TIME_S, VIDEO_PROBE_TIMEOUT_MS } from '../../constants';
import { stripVideoLocation } from '../../importing/stripVideoLocation';
import { colors } from '../../ui/theme';
import { copiesOf, fitWithin } from '../thumbnails';

// What a <video> element can tell about a chosen file, and its poster.

export type VideoProbe = {
  durationMs: number;
  width: number;
  height: number;
  thumb: Blob;
  preview: Blob;
  // True: this device cannot draw a frame, and the poster is a plain tile with a play mark.
  placeholder: boolean;
};

// Resolves on `event`; rejects on an error or when it does not come in time.
function once(video: HTMLVideoElement, event: string, act: () => void): Promise<void> {
  return new Promise((resolve, reject) => {
    const finish = (ok: boolean) => {
      clearTimeout(timer);
      video.removeEventListener(event, done);
      video.removeEventListener('error', failed);
      if (ok) resolve();
      else reject(new Error(event));
    };
    const done = () => finish(true);
    const failed = () => finish(false);
    const timer = setTimeout(failed, VIDEO_PROBE_TIMEOUT_MS);
    video.addEventListener(event, done);
    video.addEventListener('error', failed);
    act();
  });
}

async function placeholderPoster(width: number, height: number) {
  const size = fitWithin(width, height, PREVIEW_EDGE);
  const canvas = document.createElement('canvas');
  canvas.width = size.width;
  canvas.height = size.height;
  const context = canvas.getContext('2d');
  if (!context) throw new Error('canvas');
  context.fillStyle = colors.nightPanel;
  context.fillRect(0, 0, size.width, size.height);
  const edge = Math.min(size.width, size.height) / 6;
  context.fillStyle = colors.nightMuted;
  context.beginPath();
  context.moveTo(size.width / 2 - edge / 2, size.height / 2 - edge);
  context.lineTo(size.width / 2 + edge, size.height / 2);
  context.lineTo(size.width / 2 - edge / 2, size.height / 2 + edge);
  context.fill();
  return copiesOf(canvas, size.width, size.height, () => {});
}

// Null: the browser cannot read the file's length, so it counts as unreadable.
async function read(file: Blob): Promise<VideoProbe | null> {
  const url = URL.createObjectURL(file);
  const video = document.createElement('video');
  video.muted = true;
  video.playsInline = true;
  video.preload = 'metadata';
  try {
    await once(video, 'loadedmetadata', () => (video.src = url));
    const durationMs = Math.round(video.duration * 1000);
    if (!Number.isFinite(durationMs) || durationMs <= 0) return null;
    let { videoWidth: width, videoHeight: height } = video;
    if (width > 0 && height > 0) {
      try {
        video.preload = 'auto';
        await once(video, 'seeked', () => (video.currentTime = Math.min(VIDEO_POSTER_TIME_S, video.duration / 2)));
        return { durationMs, width, height, ...(await copiesOf(video, width, height)), placeholder: false };
      } catch {
        // Falls through to the plain poster.
      }
    } else {
      // The picture cannot be decoded: its size is read from the file instead. A file with no
      // picture track has none, and is not a video.
      ({ width, height } = await stripVideoLocation(file));
      if (!width || !height) return null;
    }
    return { durationMs, width, height, ...(await placeholderPoster(width, height)), placeholder: true };
  } catch {
    return null;
  } finally {
    video.removeAttribute('src');
    video.load();
    URL.revokeObjectURL(url);
  }
}

// Asked for on the confirm screen and again when sending: read once per file.
const probes = new WeakMap<Blob, Promise<VideoProbe | null>>();

export function probeVideo(file: Blob): Promise<VideoProbe | null> {
  let probe = probes.get(file);
  if (!probe) probes.set(file, (probe = read(file)));
  return probe;
}
