import type { Member, RoomCoverage } from '../api/types';

// Display text only: the server decides whether a room is covered by a subscription.

// Whose subscription keeps the room unlimited: "내 구독", "지수님의 구독", "지수님, 민아님의 구독".
export function coveredBy(
  coverage: Pick<RoomCoverage, 'subscriberIds' | 'coveredByMe'>,
  members: Pick<Member, 'userId' | 'nickname'>[],
  myId: string,
): string {
  const ids = coverage.subscriberIds;
  if (coverage.coveredByMe || ids.includes(myId)) return '내 구독';
  const names = ids
    .map((userId) => members.find((member) => member.userId === userId)?.nickname)
    .filter((nickname): nickname is string => Boolean(nickname));
  if (names.length === 0) return '다른 멤버의 구독';
  return `${names.map((name) => `${name}님`).join(', ')}의 구독`;
}

// "30일" from a server-supplied day count; null when the server did not send one,
// so callers leave the number out instead of inventing it.
export function daysText(days: number | undefined | null): string | null {
  return typeof days === 'number' && days > 0 ? `${days}일` : null;
}
