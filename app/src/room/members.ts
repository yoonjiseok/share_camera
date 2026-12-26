import type { Member, MemberPage, UploaderCount } from '../api/types';

// The pages of a member list as one list. Sorted by photo count, counts can change between
// two pages and repeat someone: the first appearance is kept.
export function uniqueMembers(pages: Pick<MemberPage, 'members'>[]): Member[] {
  const seen = new Set<string>();
  return pages
    .flatMap((page) => page.members)
    .filter((member) => !seen.has(member.userId) && Boolean(seen.add(member.userId)));
}

// Who uploaded a photo, from the gathering's uploader counts (no member list needed).
export function uploaderOf(
  counts: UploaderCount[],
  userId: string,
  myId: string,
): { name: string; nickname: string | null; profileColor: string | null; isCreator: boolean } {
  const entry = counts.find((item) => item.userId === userId);
  // Missing: the counts are older than the photo. Without a nickname: they withdrew.
  const other = entry ? (entry.nickname ?? '나간 친구') : '친구';
  return {
    name: userId === myId ? '나' : other,
    nickname: entry?.nickname ?? null,
    profileColor: entry?.profileColor ?? null,
    isCreator: entry?.isCreator === true,
  };
}
