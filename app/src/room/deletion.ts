import type { Gathering, RoomDetail } from '../api/types';

// "방 지우기": what the confirmation says and when its button opens.

// The room's name, typed exactly. Spaces around it do not count, nor does how the keyboard
// composed the Korean letters.
export function nameMatches(typed: string, roomName: string): boolean {
  const clean = (value: string) => value.trim().normalize('NFC');
  return clean(typed) !== '' && clean(typed) === clean(roomName);
}

// Photos and videos of the whole room, or null when that is not known. The gatherings' counts
// include videos; an event room's own figure does not, so it only stands in for them.
export function roomPhotoTotal(
  gatherings: Pick<Gathering, 'photoCount'>[] | undefined,
  room: Pick<RoomDetail, 'prepaid'>,
): number | null {
  if (gatherings) return gatherings.reduce((sum, gathering) => sum + gathering.photoCount, 0);
  return room.prepaid?.photoCount ?? null;
}

export type DeletionView =
  // The server refuses while a subscription runs, also one that was cancelled and has not
  // reached the end of its paid period yet.
  | { kind: 'subscribed'; cancelled: boolean }
  | { kind: 'confirm'; lines: string[]; refundHint: boolean };

export function deletionView(
  room: {
    plan: RoomDetail['plan'];
    subscription: { cancelRequestedAt: string | null } | null;
    payment: { refundable: boolean } | null;
  },
  total: number | null,
): DeletionView {
  if (room.subscription) return { kind: 'subscribed', cancelled: room.subscription.cancelRequestedAt !== null };
  const lines = [
    // A count of nothing is not said: uploads may be on their way.
    total ? `사진 ${total.toLocaleString('ko-KR')}장이 모든 사람의 앨범에서 지워져요` : '이 방의 사진이 모두 지워져요',
    '되돌릴 수 없어요',
  ];
  if (room.plan === 'prepaid') lines.push('결제한 금액은 환불되지 않아요');
  return { kind: 'confirm', lines, refundHint: room.payment?.refundable === true };
}
