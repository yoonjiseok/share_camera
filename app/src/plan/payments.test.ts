import type { Plans } from '../api/types';
import { paymentStatus, paymentTitle, refundNote, refundSummary, refundWarning } from './payments';

const plans = {
  free: { photosPerGathering: 40, lockRetentionDays: 12 },
  prepaid: { tiers: [{ tier: 'medium', maxMembers: 41, price: 1234 }] },
  subscription: { refundDays: 5 },
} as Plans;

const at = Date.parse('2026-12-26T00:00:00Z');

describe('payment wording', () => {
  it('takes the refund numbers from the server', () => {
    expect(refundSummary(plans)).toContain('5일 안에');
    expect(refundSummary(plans).split('. ')).toHaveLength(2);
    expect(refundSummary(plans)).toContain('잠긴 사진이 풀렸거나');
    expect(refundWarning(plans)).toContain('사진은 잠기지 않고, 새로 올리는 사진부터 모임당 40장');
  });

  it('names what was bought', () => {
    expect(paymentTitle({ kind: 'prepaid', tier: 'medium' }, plans)).toBe('선결제 41명');
    expect(paymentTitle({ kind: 'prepaid', tier: 'medium' }, undefined)).toBe('선결제');
    expect(paymentTitle({ kind: 'subscription', tier: null }, plans)).toBe('구독 한 달');
  });

  it('says where a payment stands', () => {
    expect(paymentStatus({ status: 'paid', refundedAt: null })).toBe('결제 완료');
    expect(paymentStatus({ status: 'refunded', refundedAt: '2026-12-25T00:00:00Z' }, at)).toBe('12월 25일 (금) 환불');
  });

  it('says why a payment cannot be refunded, or until when it can', () => {
    const paid = { status: 'paid' as const, refundable: false, refundDeadline: null };
    expect(refundNote({ ...paid, refundReason: 'PHOTOS_UNLOCKED' })).toBe('잠긴 사진이 풀려서 환불할 수 없어요');
    expect(refundNote({ ...paid, refundReason: 'PHOTO_UPLOADED' })).toContain('사진이 올라와서');
    expect(refundNote({ ...paid, refundReason: 'PERIOD_OVER' })).toContain('기간이 지났어요');
    expect(refundNote({ ...paid, refundReason: 'NOT_IN_FORCE' })).toContain('지난 결제');
    expect(refundNote({ ...paid, refundable: true, refundReason: null })).toBe('사진이 올라오기 전에 환불할 수 있어요');
    expect(
      refundNote({ ...paid, refundable: true, refundReason: null, refundDeadline: '2027-01-02T00:00:00Z' }, at),
    ).toContain('2027년 1월 2일');
    expect(refundNote({ ...paid, status: 'refunded', refundReason: 'ALREADY_REFUNDED' })).toBeNull();
  });
});
