import type { GatheringDetail, PhotoSort } from '../api/types';
import { HEARTS_REFRESH_MS, PHOTO_ADDRESS_MAX_AGE_MS } from '../constants';

// When the album reloads its photo list while only the gathering's counts are polled.

// Differs whenever a photo was added, removed, locked or unlocked. A removal and an addition
// by the same person between two polls cancel out and show at the next change.
export function gatheringSignature(
  gathering: Pick<GatheringDetail, 'photoCount' | 'visibleCount' | 'lockedCount' | 'uploaderCounts'>,
): string {
  const uploaders = gathering.uploaderCounts.map((entry) => `${entry.userId}:${entry.count}`).sort();
  return [gathering.photoCount, gathering.visibleCount, gathering.lockedCount, ...uploaders].join('|');
}

export type ListState = {
  // The screen is in view, the room still lets us in, no photo is being viewed, and few
  // enough pages are loaded to fetch them all again.
  allowed: boolean;
  open: boolean;
  sort: PhotoSort;
  // Of the gathering as last fetched, and as it was when the list was fetched.
  signature: string;
  listed: string;
  // Since the list was fetched.
  ageMs: number;
};

export function shouldReloadPhotos({ allowed, open, sort, signature, listed, ageMs }: ListState): boolean {
  if (!allowed) return false;
  if (signature !== listed) return true;
  return open && ageMs >= (sort === 'hearts' ? HEARTS_REFRESH_MS : PHOTO_ADDRESS_MAX_AGE_MS);
}
