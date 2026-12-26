import type { RoomDetail } from '../api/types';

// Which notices the room screen shows. The numbers and dates are the server's.

const DAY_MS = 24 * 60 * 60 * 1000;

// Free room: photos about to be deleted, from `deletionNoticeDays` before the date.
export function deletionNotice(
  room: Pick<RoomDetail, 'photoDeletion' | 'deletionNoticeDays'>,
  now: Date = new Date(),
): RoomDetail['photoDeletion'] {
  const deletion = room.photoDeletion;
  if (!deletion) return null;
  const from = new Date(deletion.at).getTime() - room.deletionNoticeDays * DAY_MS;
  return now.getTime() >= from ? deletion : null;
}

// Locked photos of ended gatherings. The open gathering's own locked photos have their
// banner already, so they are taken out of the room's total.
export function pastLockedNotice(
  room: Pick<RoomDetail, 'lockedPhotos'>,
  openLockedCount: number,
): RoomDetail['lockedPhotos'] {
  const locked = room.lockedPhotos;
  if (!locked) return null;
  const count = locked.count - openLockedCount;
  return count > 0 ? { count, expiresAt: locked.expiresAt } : null;
}
