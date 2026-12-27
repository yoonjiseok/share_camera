import { ApiError, errorMessage, isRoomClosed, isRoomDeleted } from '../api/errors';
import type { ApiErrorCode } from '../api/types';
import { isDeletedRoom } from '../plan/payments';
import { deletionView, nameMatches, roomPhotoTotal } from './deletion';

it('opens the button only for the exact room name', () => {
  expect(nameMatches('우리 모임', '우리 모임')).toBe(true);
  expect(nameMatches('  우리 모임 ', '우리 모임')).toBe(true);
  expect(nameMatches('우리 모임'.normalize('NFD'), '우리 모임')).toBe(true);
  expect(nameMatches('우리모임', '우리 모임')).toBe(false);
  expect(nameMatches('우리 모', '우리 모임')).toBe(false);
  expect(nameMatches('Party', 'party')).toBe(false);
  expect(nameMatches('', '')).toBe(false);
});

describe('warning lines', () => {
  const free = { plan: 'free' as const, subscription: null, payment: null };

  it('free room', () => {
    expect(deletionView(free, 1234)).toEqual({
      kind: 'confirm',
      lines: ['사진 1,234장이 모든 사람의 앨범에서 지워져요', '되돌릴 수 없어요'],
      refundHint: false,
    });
  });

  it('does not state an unknown or empty count', () => {
    for (const total of [null, 0]) {
      expect(deletionView(free, total)).toMatchObject({ lines: ['이 방의 사진이 모두 지워져요', '되돌릴 수 없어요'] });
    }
  });

  it('prepaid room: no refund, and a hint while one is still possible', () => {
    const prepaid = { plan: 'prepaid' as const, subscription: null };
    expect(deletionView({ ...prepaid, payment: { refundable: false } }, 2)).toEqual({
      kind: 'confirm',
      lines: ['사진 2장이 모든 사람의 앨범에서 지워져요', '되돌릴 수 없어요', '결제한 금액은 환불되지 않아요'],
      refundHint: false,
    });
    expect(deletionView({ ...prepaid, payment: { refundable: true } }, 2)).toMatchObject({ refundHint: true });
  });

  it('subscribed room: not offered while the subscription runs, cancelled or not', () => {
    const subscribed = { plan: 'subscription' as const, payment: null };
    expect(deletionView({ ...subscribed, subscription: { cancelRequestedAt: null } }, 2)).toEqual({
      kind: 'subscribed',
      cancelled: false,
    });
    expect(
      deletionView({ ...subscribed, subscription: { cancelRequestedAt: '2026-12-27T00:00:00Z' } }, 2),
    ).toEqual({ kind: 'subscribed', cancelled: true });
  });
});

it('counts the gatherings, videos included, before the event figure', () => {
  const prepaid = { photoCount: 3 } as NonNullable<Parameters<typeof roomPhotoTotal>[1]['prepaid']>;
  expect(roomPhotoTotal([{ photoCount: 3 }, { photoCount: 2 }], { prepaid })).toBe(5);
  expect(roomPhotoTotal(undefined, { prepaid })).toBe(3);
  expect(roomPhotoTotal(undefined, { prepaid: null })).toBeNull();
});

// What the screens poll by: a query whose error is "closed" is not asked again.
it('tells a deleted room, and stops asking it', () => {
  const deleted = new ApiError(410, 'ROOM_DELETED' as ApiErrorCode);
  expect(isRoomDeleted(deleted)).toBe(true);
  expect(isRoomClosed(deleted)).toBe(true);
  expect(isRoomDeleted(new ApiError(403, 'FORBIDDEN'))).toBe(false);
  expect(isRoomDeleted(null)).toBe(false);
  expect(errorMessage(deleted)).toBe('방 만든 사람이 지운 방이에요.');
});

it('marks a payment of a deleted room', () => {
  expect(isDeletedRoom({ roomDeleted: true })).toBe(true);
  expect(isDeletedRoom({ roomDeleted: false })).toBe(false);
  expect(isDeletedRoom({})).toBe(false);
});
