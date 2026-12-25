import type { GatheringDetail } from '../api/types';

// "모임 사진 가져오기" is offered after a gathering ended, until the server's deadline.
// Display only: the server refuses an import that arrives too late.
export type ImportAvailability =
  // The gathering is still open: photos are taken with the app camera.
  | 'notYet'
  | 'open'
  // The import period is over.
  | 'ended';

export function importAvailability(
  gathering: Pick<GatheringDetail, 'status' | 'importDeadline'>,
  now: Date = new Date(),
): ImportAvailability {
  if (gathering.status === 'open') return 'notYet';
  // No deadline from the server: not limited here.
  if (!gathering.importDeadline) return 'open';
  return now.getTime() < new Date(gathering.importDeadline).getTime() ? 'open' : 'ended';
}
