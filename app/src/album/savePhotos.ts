import { api } from '../api';
import { ApiError } from '../api/errors';
import type { Photo } from '../api/types';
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
