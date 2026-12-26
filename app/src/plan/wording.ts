import type { Plan, Plans, PrepaidTier } from '../api/types';

// How each kind of room is described. Every number and price comes from the server
// (GET /v1/plans).

export const KINDS: Plan[] = ['free', 'prepaid', 'subscription'];

export const PLAN_NAMES: Record<Plan, string> = { free: '무료 방', prepaid: '선결제 방', subscription: '구독 방' };

export const KIND_TITLES: Record<Plan, string> = {
  prepaid: '한 번 여는 행사 (선결제)',
  subscription: '정기 모임 (구독)',
  free: '무료로 시작',
};

export const VAT_NOTE = '부가세 포함';

// "300장", "1만 장".
export function photoCountText(count: number): string {
  return count >= 10_000 && count % 10_000 === 0 ? `${count / 10_000}만 장` : `${count.toLocaleString('ko-KR')}장`;
}

// "4,900원".
export const priceText = (amount: number) => `${amount.toLocaleString('ko-KR')}원`;

export const tierPrice = (plans: Plans, tier: PrepaidTier) =>
  plans.prepaid.tiers.find((option) => option.tier === tier)?.price;

const tierCaps = (plans: Plans) => plans.prepaid.tiers.map((tier) => tier.maxMembers);
const tierPrices = (plans: Plans) => plans.prepaid.tiers.map((tier) => tier.price);
const vat = (plans: Plans) => (plans.vatIncluded ? ` (${VAT_NOTE})` : '');

// The price line beside a kind that is chosen.
export function kindPrice(kind: Plan, plans: Plans): string {
  if (kind === 'prepaid') {
    const prices = tierPrices(plans);
    return `한 번 ${priceText(Math.min(...prices))}~${priceText(Math.max(...prices))}${vat(plans)}`;
  }
  if (kind === 'subscription') return `월 ${priceText(plans.subscription.monthlyPrice)}${vat(plans)}`;
  return '무료';
}

const startsText = (perDay: number) => (perDay === 1 ? '하루에 한 번' : `하루에 ${perDay}번`);

export function kindSummary(kind: Plan, plans: Plans): string {
  const { free, prepaid, subscription } = plans;
  if (kind === 'prepaid') {
    return `${tierCaps(plans).join('·')}명 중에 골라요. 행사 전날부터 행사 ${prepaid.uploadDaysAfter}일 뒤까지 올리고, 그 뒤 ${prepaid.keepDays}일 보관해요.`;
  }
  if (kind === 'subscription') {
    return `${subscription.maxMembers}명까지, 장수 제한 없이 구독하는 동안 계속 보관해요.`;
  }
  return `${free.maxMembers}명까지, 모임당 ${photoCountText(free.photosPerGathering)}, 모임 뒤 ${free.photoRetentionDays}일 보관해요. 모임은 ${startsText(free.gatheringStartsPerDay)} 시작해요.`;
}

export type ComparisonRow = { label: string; values: Record<Plan, string> };

// The three kinds side by side.
export function comparisonRows(plans: Plans): ComparisonRow[] {
  const { free, prepaid, subscription } = plans;
  const caps = tierCaps(plans);
  return [
    {
      label: '가격',
      values: {
        free: '없음',
        prepaid: `${priceText(Math.min(...tierPrices(plans)))}부터`,
        subscription: `월 ${priceText(subscription.monthlyPrice)}`,
      },
    },
    {
      label: '장수',
      values: {
        free: `모임당 ${photoCountText(free.photosPerGathering)}`,
        prepaid: `${photoCountText(prepaid.maxPhotos)}까지`,
        subscription: '제한 없음',
      },
    },
    {
      label: '인원',
      values: {
        free: `${free.maxMembers}명`,
        prepaid: `${Math.min(...caps)}~${Math.max(...caps)}명`,
        subscription: `${subscription.maxMembers}명`,
      },
    },
    { label: '모임', values: { free: '여러 번', prepaid: '행사 하나', subscription: '여러 번' } },
    {
      label: '보관',
      values: {
        free: `모임 뒤 ${free.photoRetentionDays}일`,
        prepaid: `올리기 끝난 뒤\n${prepaid.keepDays}일`,
        subscription: '구독하는 동안',
      },
    },
  ];
}

// What a room gains by becoming this kind.
export function kindGains(kind: Plan, plans: Plans): string[] {
  const { free, prepaid, subscription } = plans;
  if (kind === 'prepaid') {
    const each = prepaid.tiers.map((tier) => `${tier.maxMembers}명 ${priceText(tier.price)}`).join(' · ');
    return [
      `${each}${vat(plans)}`,
      `모임당 ${photoCountText(free.photosPerGathering)} 한도가 없어지고, 잠긴 사진이 모두 풀려요`,
      `행사 전날부터 행사 ${prepaid.uploadDaysAfter}일 뒤까지 올려요`,
      `안전 한도는 방 전체 ${photoCountText(prepaid.maxPhotos)}, 한 사람 ${photoCountText(prepaid.maxPhotosPerUploader)}이에요`,
      '선결제 방은 다른 종류로 바꿀 수 없어요. 환불되면 무료 방이 돼요',
    ];
  }
  if (kind === 'subscription') {
    return [
      kindPrice(kind, plans),
      `장수 제한이 없어지고, 잠긴 사진이 모두 풀려요`,
      `${subscription.maxMembers}명까지 들어올 수 있어요`,
      `구독이 끝나도 ${subscription.graceDays}일 동안은 그대로 내려받을 수 있어요`,
    ];
  }
  return [kindSummary('free', plans)];
}
