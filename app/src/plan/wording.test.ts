import type { Plans } from '../api/types';
import { comparisonRows, kindGains, KINDS, kindSummary, photoCountText } from './wording';

// Deliberately unlike the real numbers: the wording must come from what the server sends.
const plans: Plans = {
  free: { maxMembers: 7, photosPerGathering: 40, photoRetentionDays: 11, lockRetentionDays: 12 },
  prepaid: {
    tiers: [
      { tier: 'small', maxMembers: 21 },
      { tier: 'medium', maxMembers: 41 },
      { tier: 'large', maxMembers: 81 },
    ],
    maxPhotos: 20000,
    maxPhotosPerUploader: 123,
    uploadDaysBefore: 1,
    uploadDaysAfter: 9,
    keepDays: 33,
  },
  subscription: { maxMembers: 19, graceDays: 17 },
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
    expect(rows.map((row) => row.values.prepaid)).toEqual(['2만 장까지', '21~81명', '행사 하나', '올리기 끝난 뒤\n33일']);
    expect(kindGains('subscription', plans).join()).toContain('17일');
  });

  it('never names a price', () => {
    const everything = JSON.stringify([
      comparisonRows(plans),
      KINDS.map((kind) => [kindSummary(kind, plans), kindGains(kind, plans)]),
    ]);
    expect(everything).not.toMatch(/[0-9만천] ?원|₩|무료 체험/);
  });
});
