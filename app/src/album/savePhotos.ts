import { api } from '../api';
import { ApiError, errorMessage } from '../api/errors';
import type { Photo } from '../api/types';
import { Alert } from '../ui/alert';
import { isViewable } from './limit';
import { ensureSavePermission, saveOriginal } from './saveOriginal';

export type SaveResult = { saved: number; failed: number; denied: boolean };

function fileNameFor(photo: Photo, index: number): string {
  const day = photo.takenAt.slice(0, 10).replace(/-/g, '');
  // The server keeps the original as uploaded; the real type is in the file itself.
  return `sharecamera-${day}-${String(index + 1).padStart(3, '0')}-${photo.id.slice(0, 8)}.jpg`;
}

// Saves originals one after another. Locked photos of other people are skipped.
export async function savePhotos(
  photos: Photo[],
  onProgress?: (done: number, total: number) => void,
): Promise<SaveResult> {
  const targets = photos.filter(isViewable);
  if (!(await ensureSavePermission())) return { saved: 0, failed: 0, denied: true };
  let saved = 0;
  let failed = 0;
  for (const [index, photo] of targets.entries()) {
    try {
      const { url } = await api.getOriginalUrl(photo.id);
      await saveOriginal(url, fileNameFor(photo, index));
      saved += 1;
    } catch (error) {
      // Login expired: stop instead of failing every remaining photo.
      if (error instanceof ApiError && error.status === 401) throw error;
      failed += 1;
    }
    onProgress?.(index + 1, targets.length);
  }
  return { saved, failed, denied: false };
}

// Saves the given photos, or every photo of a gathering, as originals: reports progress
// through onStatus and tells the result. Returns false when nothing could be started.
export async function saveAndTell(
  targets: Photo[] | { gatheringId: string },
  onStatus: (text: string) => void,
): Promise<boolean> {
  onStatus('저장할 사진을 준비하고 있어요');
  try {
    const list = Array.isArray(targets) ? targets : await loadAllPhotos(targets.gatheringId);
    const result = await savePhotos(list, (done, total) => onStatus(`원본 저장 중 ${done} / ${total}`));
    if (result.denied) Alert.alert('저장할 수 없어요', '설정에서 사진 추가를 허용해 주세요.');
    else if (result.saved === 0 && result.failed === 0) Alert.alert('저장할 사진이 없어요');
    else if (result.failed > 0) {
      Alert.alert(`${result.saved}장을 저장했어요`, `${result.failed}장은 저장하지 못했어요. 다시 시도해 주세요.`);
    } else Alert.alert(`${result.saved}장을 원본으로 저장했어요`);
    return true;
  } catch (error) {
    Alert.alert('저장하지 못했어요', errorMessage(error));
    return false;
  }
}

// Loads every page of a gathering's photos (for "모임 전체 저장").
export async function loadAllPhotos(gatheringId: string): Promise<Photo[]> {
  const all: Photo[] = [];
  let cursor: string | undefined;
  do {
    const page = await api.listPhotos(gatheringId, { cursor, limit: 100 });
    all.push(...page.photos);
    cursor = page.nextCursor ?? undefined;
  } while (cursor);
  return all;
}
