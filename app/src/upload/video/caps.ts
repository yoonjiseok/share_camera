import type { VideoState } from '../../api/types';
import { formatBytes, formatLength } from '../../ui/format';

// What can be said about a chosen video before it is sent. The server decides again.

export const VIDEO_NOT_ALLOWED_TEXT = '동영상은 선결제 방에서만 올릴 수 있어요';

export const isVideoFile = (file: { type: string; name: string }) =>
  file.type.startsWith('video/') || /\.(mp4|mov|m4v|3gp|webm|mkv|avi)$/i.test(file.name);

export type VideoCandidate = { size: number; durationMs: number };

type Limits = Pick<
  VideoState,
  'allowed' | 'maxDurationSeconds' | 'maxBytes' | 'perUploader' | 'uploaderCount' | 'roomBytesLimit' | 'roomBytesUsed'
>;

// Already counted by the server, or waiting here to be: `count` videos waiting to start, and
// the sizes of unfinished uploads, one of which the same file would resume.
export type Waiting = { count: number; bytes: number; unfinishedSizes: number[] };

const NOTHING: Waiting = { count: 0, bytes: 0, unfinishedSizes: [] };

// One entry per candidate, in order: why it cannot go, or null. Those that can go are counted
// against the ones after them.
export function checkVideos(candidates: VideoCandidate[], limits: Limits, waiting: Waiting = NOTHING): (string | null)[] {
  let count = limits.uploaderCount + waiting.count;
  let bytes = limits.roomBytesUsed + waiting.bytes;
  const unfinished = [...waiting.unfinishedSizes];
  return candidates.map(({ size, durationMs }) => {
    if (!limits.allowed) return VIDEO_NOT_ALLOWED_TEXT;
    if (Math.round(durationMs) > limits.maxDurationSeconds * 1000) {
      return `${formatLength(limits.maxDurationSeconds)} 넘는 동영상은 올릴 수 없어요`;
    }
    if (size > limits.maxBytes) return `${formatBytes(limits.maxBytes)}가 넘는 동영상은 올릴 수 없어요`;
    // Probably an upload that was left unfinished: it has its place already.
    const resumed = unfinished.indexOf(size);
    if (resumed >= 0) {
      unfinished.splice(resumed, 1);
      return null;
    }
    if (count >= limits.perUploader) return `동영상은 한 사람이 ${limits.perUploader}개까지 올릴 수 있어요`;
    if (bytes + size > limits.roomBytesLimit) return '이 방의 동영상 용량이 가득 찼어요';
    count += 1;
    bytes += size;
    return null;
  });
}
