import type { Plan, Plans } from '../api/types';

// How each kind of room is described. Every number comes from the server (GET /v1/plans),
// and there are no prices: none are decided.

export const KINDS: Plan[] = ['free', 'prepaid', 'subscription'];

export const PLAN_NAMES: Record<Plan, string> = { free: '무료 방', prepaid: '선결제 방', subscription: '구독 방' };

export const KIND_TITLES: Record<Plan, string> = {
  prepaid: '한 번 여는 행사 (선결제)',
  subscription: '정기 모임 (구독)',
  free: '무료로 시작',
};

// "300장", "1만 장".
export function photoCountText(count: number): string {
  return count >= 10_000 && count % 10_000 === 0 ? `${count / 10_000}만 장` : `${count.toLocaleString('ko-KR')}장`;
}

const tierCaps = (plans: Plans) => plans.prepaid.tiers.map((tier) => tier.maxMembers);

export function kindSummary(kind: Plan, plans: Plans): string {
  const { free, prepaid, subscription } = plans;
  if (kind === 'prepaid') {
    return `${tierCaps(plans).join('·')}명 중에 골라요. 행사 전날부터 행사 ${prepaid.uploadDaysAfter}일 뒤까지 올리고, 그 뒤 ${prepaid.keepDays}일 보관해요.`;
  }
  if (kind === 'subscription') {
    return `${subscription.maxMembers}명까지, 장수 제한 없이 구독하는 동안 계속 보관해요.`;
  }
  return `${free.maxMembers}명까지, 모임당 ${photoCountText(free.photosPerGathering)}(첫 모임은 제한 없음), 모임 뒤 ${free.photoRetentionDays}일 보관해요.`;
}

export type ComparisonRow = { label: string; values: Record<Plan, string> };

// The three kinds side by side.
export function comparisonRows(plans: Plans): ComparisonRow[] {
  const { free, prepaid, subscription } = plans;
  const caps = tierCaps(plans);
  return [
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
    return [
      `모임당 ${photoCountText(free.photosPerGathering)} 한도가 없어지고, 잠긴 사진이 모두 풀려요`,
      `행사 전날부터 행사 ${prepaid.uploadDaysAfter}일 뒤까지 올려요`,
      `안전 한도는 방 전체 ${photoCountText(prepaid.maxPhotos)}, 한 사람 ${photoCountText(prepaid.maxPhotosPerUploader)}이에요`,
      '선결제 방은 다른 종류로 다시 바꿀 수 없어요',
    ];
  }
  if (kind === 'subscription') {
    return [
      `장수 제한이 없어지고, 잠긴 사진이 모두 풀려요`,
      `${subscription.maxMembers}명까지 들어올 수 있어요`,
      `구독이 끝나도 ${subscription.graceDays}일 동안은 그대로 내려받을 수 있어요`,
    ];
  }
  return [kindSummary('free', plans)];
}
