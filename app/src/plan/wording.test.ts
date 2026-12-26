import type { Plans } from '../api/types';
import { comparisonRows, kindGains, kindPrice, kindSummary, photoCountText, tierPrice } from './wording';

// Deliberately unlike the real numbers: the wording must come from what the server sends.
const plans: Plans = {
  currency: 'KRW',
  vatIncluded: true,
  free: {
    maxMembers: 7,
    photosPerGathering: 40,
    photoRetentionDays: 11,
    lockRetentionDays: 12,
    gatheringStartsPerDay: 2,
    limitWarningAt: 30,
  },
  prepaid: {
    tiers: [
      { tier: 'small', maxMembers: 21, price: 1100 },
      { tier: 'medium', maxMembers: 41, price: 2200 },
      { tier: 'large', maxMembers: 81, price: 13300 },
    ],
    maxPhotos: 20000,
    maxPhotosPerUploader: 123,
    uploadDaysBefore: 1,
    uploadDaysAfter: 9,
    keepDays: 33,
  },
  subscription: { maxMembers: 19, graceDays: 17, monthlyPrice: 1700, refundDays: 5 },
};

describe('plan wording', () => {
  it('formats counts', () => {
    expect(photoCountText(300)).toBe('300장');
    expect(photoCountText(10000)).toBe('1만 장');
    expect(photoCountText(12500)).toBe('12,500장');
  });

  it('uses the server’s numbers', () => {
    expect(kindSummary('free', plans)).toContain('7명까지, 모임당 40장');
    expect(kindSummary('prepaid', plans)).toContain('21·41·81명');
    expect(kindSummary('subscription', plans)).toContain('19명까지');
    const rows = comparisonRows(plans);
    expect(rows.map((row) => row.values.prepaid)).toEqual(['1,100원부터', '2만 장까지', '21~81명', '행사 하나', '올리기 끝난 뒤\n33일']);
    expect(kindGains('subscription', plans).join()).toContain('17일');
  });

  it('takes every price from the server, saying VAT is in it', () => {
    expect(kindPrice('free', plans)).toBe('무료');
    expect(kindPrice('prepaid', plans)).toBe('한 번 1,100원~13,300원 (부가세 포함)');
    expect(kindPrice('subscription', plans)).toBe('월 1,700원 (부가세 포함)');
    expect(comparisonRows(plans)[0].values).toEqual({ free: '없음', prepaid: '1,100원부터', subscription: '월 1,700원' });
    expect(kindGains('prepaid', plans)[0]).toBe('21명 1,100원 · 41명 2,200원 · 81명 13,300원 (부가세 포함)');
    expect(tierPrice(plans, 'large')).toBe(13300);
  });

  it('gives the first gathering of a free room no exception', () => {
    expect(kindSummary('free', plans)).toContain('하루에 2번 시작해요');
    expect(kindSummary('free', plans)).not.toContain('첫 모임');
  });
});
