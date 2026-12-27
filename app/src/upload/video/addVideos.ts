import type { PhotoSource, VideoState } from '../../api/types';
import { download } from '../../album/handOver';
import { stripVideoLocation } from '../../importing/stripVideoLocation';
import { Alert } from '../../ui/alert';
import { UploadError, type UploadErrorCode } from '../errors';
import { videoUploader } from '../index';
import { onCellular } from '../platform';
import { checkVideos } from './caps';
import { videoHash } from './hash';
import { probeVideo } from './probe';

const REASONS: Partial<Record<UploadErrorCode, string>> = {
  LOCATION: '위치 정보를 지울 수 없어요',
  FORMAT: 'MP4나 MOV 동영상만 올릴 수 있어요',
  FILE: '동영상 파일을 읽지 못했어요',
};
const UNREADABLE = '이 브라우저에서 열 수 없는 동영상이에요';

// What is queued or left unfinished, for the check of the caps.
export function waitingVideos(gatheringId: string) {
  const { items, unfinished } = videoUploader.getSnapshot();
  const queued = items.filter(
    (item) => item.gatheringId === gatheringId && item.status !== 'failed' && item.photoId === undefined,
  );
  return {
    count: queued.length,
    bytes: queued.reduce((sum, item) => sum + item.byteSize, 0),
    unfinishedSizes: unfinished.map((record) => record.byteSize),
  };
}

let warned = false;

// Asked once per visit, on mobile data only.
function agreeToCellular(): Promise<boolean> {
  if (warned || !onCellular()) return Promise.resolve(true);
  return new Promise((resolve) => {
    Alert.alert('모바일 데이터로 올리면 요금이 나올 수 있어요', undefined, [
      {
        text: '계속',
        onPress: () => {
          warned = true;
          resolve(true);
        },
      },
      { text: '취소', style: 'cancel', onPress: () => resolve(false) },
    ]);
  });
}

// A video just recorded may exist nowhere else. Downloading it does not read it into memory.
function offerToKeep(title: string, message: string, files: File[]) {
  Alert.alert(
    title,
    message,
    files.length > 0
      ? [
          { text: '휴대폰에 저장', onPress: () => files.forEach((file) => download(file, file.name || 'video.mp4')) },
          { text: '닫기', style: 'cancel' },
        ]
      : undefined,
  );
}

// Checks each video, removes its location and hands it to the uploader, one at a time. Says
// which were not taken in, and why.
export async function addVideos(
  gatheringId: string,
  files: File[],
  source: PhotoSource,
  limits: VideoState,
  onProgress?: (done: number, total: number) => void,
): Promise<void> {
  if (files.length === 0) return;
  if (!(await agreeToCellular())) {
    if (source === 'camera') offerToKeep('동영상을 올리지 않았어요', '방금 찍은 동영상은 따로 저장해 두세요.', files);
    return;
  }
  const refused: string[] = [];
  const unsaved: File[] = [];
  // What this call has queued is not in the room's figures yet.
  let taken = { count: 0, bytes: 0 };
  for (const [index, file] of files.entries()) {
    onProgress?.(index, files.length);
    const name = source === 'camera' ? '방금 찍은 동영상' : file.name;
    let reason: string | null = null;
    try {
      const probe = await probeVideo(file);
      if (!probe) reason = UNREADABLE;
      else {
        const waiting = waitingVideos(gatheringId);
        reason = checkVideos([{ size: file.size, durationMs: probe.durationMs }], limits, {
          count: Math.max(taken.count, waiting.count),
          bytes: Math.max(taken.bytes, waiting.bytes),
          unfinishedSizes: waiting.unfinishedSizes,
        })[0];
      }
      if (probe && !reason) {
        const video = await stripVideoLocation(file);
        const fallback = source === 'camera' ? Date.now() : file.lastModified || Date.now();
        videoUploader.enqueue({
          gatheringId,
          source,
          name,
          file: video.blob,
          mimeType: video.mimeType,
          contentHash: await videoHash(video.blob),
          durationMs: probe.durationMs,
          width: probe.width,
          height: probe.height,
          takenAt: source === 'camera' ? new Date().toISOString() : (video.takenAt ?? new Date(fallback).toISOString()),
          thumb: probe.thumb,
          preview: probe.preview,
        });
        taken = { count: taken.count + 1, bytes: taken.bytes + file.size };
      }
    } catch (error) {
      const code = error instanceof UploadError ? error.code : null;
      reason = (code && REASONS[code]) ?? '올릴 준비를 하지 못했어요';
    }
    if (reason) {
      refused.push(`${name}: ${reason}`);
      if (source === 'camera') unsaved.push(file);
    }
  }
  if (refused.length > 0) offerToKeep(`동영상 ${refused.length}개는 올리지 않았어요`, refused.join('\n'), unsaved);
}
