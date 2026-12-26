import type { GatheringDetail, Photo } from '../api/types';

// Display logic only. The server decides the limit and which photos are locked;
// nothing here is sent back or used to allow or refuse an upload.

export type LimitState = 'unlimited' | 'ok' | 'near' | 'over';

export type LimitSummary = {
  state: LimitState;
  // Photos in the gathering that count toward the limit (visible + locked).
  used: number;
  limit: number | null;
  lockedCount: number;
  // "64 / 100장" with a limit, "64장" without.
  countLabel: string;
};

export function limitSummary(
  gathering: Pick<GatheringDetail, 'photoLimit' | 'limitWarningAt' | 'visibleCount' | 'lockedCount'>,
): LimitSummary {
  const { photoLimit: limit, limitWarningAt, lockedCount } = gathering;
  const used = gathering.visibleCount + lockedCount;
  if (limit === null) {
    return { state: 'unlimited', used, limit, lockedCount, countLabel: `${used}장` };
  }
  const state: LimitState =
    lockedCount > 0 || used > limit ? 'over' : limitWarningAt !== null && used >= limitWarningAt ? 'near' : 'ok';
  return { state, used, limit, lockedCount, countLabel: `${used} / ${limit}장` };
}

export type TileKind =
  // Someone else's locked photo: no image is available, show a lock.
  | 'locked'
  // My own locked photo: I still see it, marked as locked for the others.
  | 'mineLocked'
  | 'normal';

export function tileKind(photo: Pick<Photo, 'locked' | 'mine' | 'thumbUrl'>): TileKind {
  if (!photo.locked) return photo.thumbUrl ? 'normal' : 'locked';
  return photo.mine && photo.thumbUrl ? 'mineLocked' : 'locked';
}

// Whether the photo can be opened, saved and hearted by this user.
export function isViewable(photo: Pick<Photo, 'locked' | 'mine' | 'thumbUrl'>): boolean {
  return tileKind(photo) !== 'locked';
}

// The earliest date on which a locked photo will be deleted, or null when none is locked.
export function earliestLockExpiry(photos: Pick<Photo, 'locked' | 'lockExpiresAt'>[]): string | null {
  let earliest: string | null = null;
  for (const photo of photos) {
    if (!photo.locked || !photo.lockExpiresAt) continue;
    if (earliest === null || new Date(photo.lockExpiresAt) < new Date(earliest)) earliest = photo.lockExpiresAt;
  }
  return earliest;
}

// Grid layout: viewable photos keep their order; other people's locked photos are
// collapsed at the end into at most `maxLockTiles` tiles, the last one showing "+N".
export type GridTile =
  | { type: 'photo'; photo: Photo }
  | { type: 'lock'; key: string }
  | { type: 'more'; key: string; count: number };

export function gridTiles(photos: Photo[], maxLockTiles = 4): GridTile[] {
  const tiles: GridTile[] = photos.filter(isViewable).map((photo) => ({ type: 'photo', photo }));
  const hidden = photos.length - tiles.length;
  if (hidden <= maxLockTiles) {
    for (let i = 0; i < hidden; i += 1) tiles.push({ type: 'lock', key: `lock-${i}` });
    return tiles;
  }
  for (let i = 0; i < maxLockTiles - 1; i += 1) tiles.push({ type: 'lock', key: `lock-${i}` });
  tiles.push({ type: 'more', key: 'lock-more', count: hidden - (maxLockTiles - 1) });
  return tiles;
}
