import type { Payment, Plans } from '../api/types';
import { dayOf } from './dates';
import { photoCountText, priceText } from './wording';

// What the payer reads about payments and refunds. The server decides what can be refunded.
// This is a short summary, not the refund policy (its wording is not decided yet).

export function refundSummary(plans: Plans): string {
  return `선결제는 행사에 사진이 한 장도 올라오지 않았을 때(뺀 사진 포함), 구독은 결제한 지 ${plans.subscription.refundDays}일 안에 그 뒤 올라온 사진이 없을 때만 전액 환불돼요. 결제로 잠긴 사진이 풀렸거나 그 밖의 경우에는 환불되지 않고, 구독은 해지하면 결제한 기간까지 쓸 수 있어요.`;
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

// Why a paid one cannot be refunded, or until when it can; null when there is nothing to add.
export function refundNote(
  payment: Pick<Payment, 'status' | 'refundable' | 'refundReason' | 'refundDeadline'>,
  now?: number,
): string | null {
  if (payment.status !== 'paid') return null;
  if (payment.refundable) {
    return payment.refundDeadline
      ? `${dayOf(payment.refundDeadline, now)}까지, 사진이 올라오기 전에 환불할 수 있어요`
      : '사진이 올라오기 전에 환불할 수 있어요';
  }
  if (payment.refundReason === 'PHOTOS_UNLOCKED') return '잠긴 사진이 풀려서 환불할 수 없어요';
  if (payment.refundReason === 'PHOTO_UPLOADED') return '사진이 올라와서 환불할 수 없어요';
  if (payment.refundReason === 'PERIOD_OVER') return '환불할 수 있는 기간이 지났어요';
  return '지난 결제라 환불할 수 없어요';
}
