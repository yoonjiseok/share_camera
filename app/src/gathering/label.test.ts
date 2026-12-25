import { gatheringDate, gatheringLabel, gatheringOrdinal, gatheringCaption } from './label';

// 2026-12-25 12:00 in Korea.
const NOW = Date.parse('2026-12-25T03:00:00Z');

describe('gatheringLabel', () => {
  it('shows the ordinal, the date and the weekday', () => {
    expect(gatheringLabel({ number: 3, startedAt: '2026-12-01T05:30:00Z' }, NOW)).toBe('3번째 모임 · 12월 1일 (화)');
    expect(gatheringLabel({ number: 1, startedAt: '2026-12-02T10:00:00Z' }, NOW)).toBe('1번째 모임 · 12월 2일 (수)');
    expect(gatheringLabel({ number: 12, startedAt: '2026-01-04T03:00:00Z' }, NOW)).toBe('12번째 모임 · 1월 4일 (일)');
  });

  it('tells apart two gatherings of the same day by their ordinal', () => {
    const morning = gatheringLabel({ number: 4, startedAt: '2026-12-01T02:00:00Z' }, NOW);
    const evening = gatheringLabel({ number: 5, startedAt: '2026-12-01T10:00:00Z' }, NOW);
    expect(morning).toBe('4번째 모임 · 12월 1일 (화)');
    expect(evening).toBe('5번째 모임 · 12월 1일 (화)');
  });
});

describe('gatheringDate', () => {
  it('uses the Korean calendar day, not UTC or the phone time zone', () => {
    // 15:00 UTC is midnight in Korea: already the next day there.
    expect(gatheringDate('2026-12-01T14:59:59Z', NOW)).toBe('12월 1일 (화)');
    expect(gatheringDate('2026-12-01T15:00:00Z', NOW)).toBe('12월 2일 (수)');
    // The same instant written with another offset.
    expect(gatheringDate('2026-12-01T10:00:00-05:00', NOW)).toBe('12월 2일 (수)');
  });

  it('crosses month and year ends in Korea time', () => {
    expect(gatheringDate('2026-11-30T15:30:00Z', NOW)).toBe('12월 1일 (화)');
    // 2026-12-31 20:00 UTC is January 1 in Korea, which is next year seen from NOW.
    expect(gatheringDate('2026-12-31T20:00:00Z', NOW)).toBe('2027년 1월 1일 (금)');
  });

  it('adds the year for gatherings of another year', () => {
    expect(gatheringDate('2025-12-01T05:00:00Z', NOW)).toBe('2025년 12월 1일 (월)');
    expect(gatheringDate('2026-01-01T00:00:00Z', NOW)).toBe('1월 1일 (목)');
  });
});

describe('gatheringOrdinal', () => {
  it('counts with digits', () => {
    expect(gatheringOrdinal(1)).toBe('1번째 모임');
    expect(gatheringOrdinal(21)).toBe('21번째 모임');
  });
});

describe('gatheringCaption', () => {
  const now = Date.parse('2026-12-25T03:00:00Z');
  it('shows only the date under a default name', () => {
    expect(gatheringCaption({ name: '3번째 모임', number: 3, startedAt: '2026-12-01T05:30:00Z' }, now)).toBe(
      '12월 1일 (화)',
    );
  });
  it('keeps the ordinal under a name somebody gave', () => {
    expect(gatheringCaption({ name: '성수 브런치', number: 3, startedAt: '2026-12-01T05:30:00Z' }, now)).toBe(
      '3번째 모임 · 12월 1일 (화)',
    );
  });
});
