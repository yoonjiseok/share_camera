import type { PhotoSource } from '../api/types';
import { handOver } from '../album/handOver';
import { MAX_ORIGINAL_BYTES } from '../constants';
import { stripLocation } from '../importing/stripLocation';
import { Alert } from '../ui/alert';
import { UploadError, type UploadErrorCode } from './errors';
import { uploadQueue } from './index';

const REASONS: Partial<Record<UploadErrorCode, string>> = {
  LOCATION: '위치 정보를 지울 수 없어요',
  FORMAT: 'JPEG, HEIC, PNG, WebP 사진만 올릴 수 있어요',
  FILE: '사진 파일을 읽지 못했어요',
  QUOTA: '휴대폰 저장 공간이 부족해요',
  SIZE: '50MB가 넘는 사진은 올릴 수 없어요',
};

// Removes the location from each file and queues it, one at a time. Says which photos were
// not taken in, and why. Resolves with how many were refused.
export async function addPhotos(
  gatheringId: string,
  files: File[],
  source: PhotoSource,
  onProgress?: (done: number, total: number) => void,
): Promise<number> {
  const refused: string[] = [];
  // Photos just taken that were not taken in: they may exist nowhere else.
  const unsaved: File[] = [];
  for (const [index, file] of files.entries()) {
    onProgress?.(index, files.length);
    // Camera files have meaningless names ("image.jpg").
    const name = source === 'camera' ? '방금 찍은 사진' : file.name;
    try {
      // Checked before the file is read: nothing over the server's maximum is queued.
      if (file.size > MAX_ORIGINAL_BYTES) throw new UploadError('SIZE');
      const photo = await stripLocation(file);
      const fallback = source === 'camera' ? Date.now() : file.lastModified || Date.now();
      await uploadQueue.enqueue({
        gatheringId,
        source,
        name,
        blob: photo.blob,
        mimeType: photo.mimeType,
        // A camera photo is taken now; a chosen one carries its own time.
        takenAt: source === 'camera' ? new Date().toISOString() : (photo.takenAt ?? new Date(fallback).toISOString()),
      });
    } catch (error) {
      const code = error instanceof UploadError ? error.code : null;
      refused.push(`${name}: ${(code && REASONS[code]) ?? '올릴 준비를 하지 못했어요'}`);
      if (source === 'camera') unsaved.push(file);
    }
  }
  if (refused.length > 0) {
    const shown = refused.slice(0, 8);
    if (refused.length > shown.length) shown.push(`외 ${refused.length - shown.length}장`);
    // The file goes to this phone only, as the camera made it.
    const keep = () => void handOver(unsaved.map((file, i) => ({ blob: file, name: file.name || `photo-${i + 1}.jpg` })));
    Alert.alert(
      `${refused.length}장은 올리지 않았어요`,
      shown.join('\n'),
      unsaved.length > 0 ? [{ text: '휴대폰에 저장', onPress: keep }, { text: '닫기', style: 'cancel' }] : undefined,
    );
  }
  return refused.length;
}
