import {
  ddayLabel,
  eventDay,
  koreanDay,
  lastUploadDay,
  momentOf,
  nearCap,
  stillKept,
  windowState,
  eventDateControl,
  lastEventDay,
} from './dates';

const at = (iso: string) => Date.parse(iso);
// An event on 27 December: uploads from the 26th until the end of 11 January, Korea time.
const window = { uploadFrom: '2026-12-25T15:00:00Z', uploadUntil: '2027-01-11T15:00:00Z' };

describe('Korean calendar dates', () => {
  it('turns over at midnight in Korea, not in UTC', () => {
    expect(koreanDay('2026-12-26T14:59:59Z')).toBe('2026-12-26');
    expect(koreanDay('2026-12-26T15:00:00Z')).toBe('2026-12-27');
  });

  it('writes an event date with its weekday, and the year only when it differs', () => {
    expect(eventDay('2026-12-27', at('2026-12-26T00:00:00Z'))).toBe('12월 27일 (일)');
    expect(eventDay('2027-01-02', at('2026-12-26T00:00:00Z'))).toBe('2027년 1월 2일 (토)');
  });

  it('writes a deadline with its Korean time of day', () => {
    expect(momentOf('2027-01-02T00:00:00Z', at('2027-01-01T00:00:00Z'))).toBe('1월 2일 (토) 오전 9:00');
    expect(momentOf('2027-01-02T15:30:00Z', at('2026-12-26T00:00:00Z'))).toBe('2027년 1월 3일 (일) 오전 12:30');
  });

  it('counts D-day in Korean days', () => {
    expect(ddayLabel('2026-12-27', at('2026-12-24T03:00:00Z'))).toBe('D-3');
    expect(ddayLabel('2026-12-27', at('2026-12-26T14:59:00Z'))).toBe('D-1');
    expect(ddayLabel('2026-12-27', at('2026-12-26T15:00:00Z'))).toBe('D-Day');
    expect(ddayLabel('2026-12-27', at('2026-12-29T00:00:00Z'))).toBe('D+2');
  });
});

describe('upload window', () => {
  it('is open from the first instant and closed from the last', () => {
    expect(windowState(window, at('2026-12-25T14:59:59Z'))).toBe('before');
    expect(windowState(window, at('2026-12-25T15:00:00Z'))).toBe('during');
    expect(windowState(window, at('2027-01-11T14:59:59Z'))).toBe('during');
    expect(windowState(window, at('2027-01-11T15:00:00Z'))).toBe('after');
  });

  it('names the last day, not the midnight after it', () => {
    expect(lastUploadDay(window.uploadUntil, at('2027-01-01T00:00:00Z'))).toBe('1월 11일 (월)');
  });
});

describe('nearCap', () => {
  it('is true within 10% of the cap only', () => {
    expect(nearCap(269, 300)).toBe(false);
    expect(nearCap(270, 300)).toBe(true);
    expect(nearCap(8999, 10000)).toBe(false);
    expect(nearCap(10000, 10000)).toBe(true);
    expect(nearCap(0, 0)).toBe(false);
  });
});

describe('stillKept', () => {
  it('gives the date only while it is ahead', () => {
    expect(stillKept('2027-01-25T00:00:00Z', at('2027-01-01T00:00:00Z'))).toBe('2027-01-25T00:00:00Z');
    expect(stillKept('2027-01-25T00:00:00Z', at('2027-01-25T00:00:00Z'))).toBeNull();
    expect(stillKept(null)).toBeNull();
  });
});

it('offers to move the event only while it can, and tells its creator why it cannot', () => {
  expect(eventDateControl(true, true)).toBe('change');
  expect(eventDateControl(true, false)).toBe('fixed');
  expect(eventDateControl(false, false)).toBe('none');
});

it('takes event dates up to 365 Korean days ahead', () => {
  // 2026-12-27 in Korea.
  expect(lastEventDay(Date.parse('2026-12-26T16:00:00Z'))).toBe('2027-12-27');
});
