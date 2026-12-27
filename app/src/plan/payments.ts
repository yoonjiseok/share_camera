import type { Payment, Plans } from '../api/types';
import { dayOf, momentOf } from './dates';
import { photoCountText, priceText } from './wording';

// What the payer reads about payments and refunds. The server decides what can be refunded.
// This is a short summary, not the refund policy (its wording is not decided yet).

export function refundSummary(plans: Plans): string {
  return `선결제는 행사에 사진이 한 장도 올라오지 않았을 때(뺀 사진 포함), 구독은 결제한 지 ${plans.subscription.refundDays}일 안에 그 뒤 올라온 사진도 시작한 모임도 없을 때만 전액 환불돼요. 어느 쪽이든 결제한 뒤 새로 들어온 사람이 있거나 결제로 잠긴 사진이 풀렸거나 그 밖의 경우에는 환불되지 않고, 구독은 해지하면 결제한 기간까지 쓸 수 있어요.`;
}

// Said before a refund: what happens to the room and its photos.
export function refundWarning(plans: Plans): string {
  return `방이 바로 무료 방이 돼요. 이미 올린 사진은 잠기지 않고, 새로 올리는 사진부터 모임당 ${photoCountText(plans.free.photosPerGathering)} 한도가 적용돼요.`;
}

export function paymentTitle(payment: Pick<Payment, 'kind' | 'tier'>, plans: Plans | undefined): string {
  if (payment.kind === 'subscription') return '구독 한 달';
  const members = plans?.prepaid.tiers.find((option) => option.tier === payment.tier)?.maxMembers;
  return members ? `선결제 ${members}명` : '선결제';
}

export function paymentStatus(payment: Pick<Payment, 'status' | 'refundedAt'>, now?: number): string {
  if (payment.status === 'refunded') {
    return payment.refundedAt ? `${dayOf(payment.refundedAt, now)} 환불` : '환불됨';
  }
  return payment.status === 'cancelled' ? '취소됨' : '결제 완료';
}

export const paymentLine = (payment: Pick<Payment, 'amount' | 'paidAt'>, now?: number) =>
  `${priceText(payment.amount)} · ${dayOf(payment.paidAt, now)}`;

// The room was deleted by its creator. Read this way until the generated type has the field.
export const isDeletedRoom = (payment: object) => (payment as { roomDeleted?: boolean }).roomDeleted === true;

// The server's reason codes. Looked up by string: it may send one the app does not know.
const REFUND_REASONS: Record<string, string> = {
  ALREADY_REFUNDED: '지난 결제라 환불할 수 없어요',
  NOT_IN_FORCE: '지난 결제라 환불할 수 없어요',
  PHOTOS_UNLOCKED: '잠긴 사진이 풀려서 환불할 수 없어요',
  PHOTO_UPLOADED: '사진이 올라와서 환불할 수 없어요',
  GATHERING_STARTED: '결제한 뒤 모임을 시작해서 환불할 수 없어요',
  MEMBER_JOINED: '결제한 뒤 새로 들어온 사람이 있어서 환불할 수 없어요',
  PERIOD_OVER: '환불할 수 있는 기간이 지났어요',
};

// Why a paid one cannot be refunded, or until when it can; null when there is nothing to add.
export function refundNote(
  payment: Pick<Payment, 'status' | 'refundable' | 'refundDeadline'> & { refundReason?: string | null },
  now?: number,
): string | null {
  if (payment.status !== 'paid') return null;
  if (payment.refundable) {
    return payment.refundDeadline
      ? `${momentOf(payment.refundDeadline, now)}까지, 방을 쓰기 전에 환불할 수 있어요`
      : '방을 쓰기 전에 환불할 수 있어요';
  }
  return REFUND_REASONS[payment.refundReason ?? ''] ?? '환불할 수 없는 결제예요';
}
