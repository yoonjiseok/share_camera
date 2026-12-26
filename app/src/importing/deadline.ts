import type { GatheringDetail } from '../api/types';

// Choosing photos stays possible after a gathering ended, until the server's deadline.
// Display only: the server refuses an upload that arrives too late.
export type ImportAvailability =
  // The gathering is still open.
  | 'notYet'
  | 'open'
  // The upload period is over.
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
