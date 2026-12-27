import type { PrepaidState } from '../api/types';
import { gatheringDate, inKorea } from '../gathering/label';
import { formatTime } from '../ui/format';

// Event rooms are dated by the Korean calendar, whatever time zone the phone is in.
// Display only: the server decides whether an upload is accepted.

const DAY_MS = 24 * 60 * 60 * 1000;

// "2026-12-27": the Korean calendar date of an instant.
export function koreanDay(at: string | number = Date.now()): string {
  return inKorea(at).toISOString().slice(0, 10);
}

// The furthest event date the server accepts.
export const EVENT_DATE_MAX_DAYS = 365;
export const lastEventDay = (now: number = Date.now()) => koreanDay(now + EVENT_DATE_MAX_DAYS * DAY_MS);

// "12월 27일 (일)" for an instant.
export const dayOf = (at: string, now?: number) => gatheringDate(at, now);

// "1월 2일 (토) 오전 9:00", for a deadline that ends at that instant and not with the day.
export const momentOf = (at: string, now?: number) => `${gatheringDate(at, now)} ${formatTime(at)}`;

// The same for a calendar date such as an event date.
export const eventDay = (date: string, now?: number) => gatheringDate(`${date}T00:00:00+09:00`, now);

// "D-3" before the event, "D-Day" on it, "D+2" after it.
export function ddayLabel(eventDate: string, now: number = Date.now()): string {
  const days = Math.round((Date.parse(eventDate) - Date.parse(koreanDay(now))) / DAY_MS);
  if (days === 0) return 'D-Day';
  return days > 0 ? `D-${days}` : `D+${-days}`;
}

export type WindowState = 'before' | 'during' | 'after';

// `uploadUntil` is exclusive: from that instant on nothing is accepted.
export function windowState(
  prepaid: Pick<PrepaidState, 'uploadFrom' | 'uploadUntil'>,
  now: number = Date.now(),
): WindowState {
  if (now < Date.parse(prepaid.uploadFrom)) return 'before';
  return now < Date.parse(prepaid.uploadUntil) ? 'during' : 'after';
}

// The last day on which photos can be added: the day before an exclusive midnight.
export function lastUploadDay(uploadUntil: string, now?: number): string {
  return gatheringDate(new Date(Date.parse(uploadUntil) - 1).toISOString(), now);
}

// The date until which a room whose subscription ended keeps its photos, while still ahead.
export function stillKept(retentionUntil: string | null | undefined, now: number = Date.now()): string | null {
  return retentionUntil && Date.parse(retentionUntil) > now ? retentionUntil : null;
}

// Within 10% of a safety cap; most events never get there.
export function nearCap(count: number, max: number): boolean {
  return max > 0 && count * 10 >= max * 9;
}

export const EVENT_DATE_FIXED = '사진이 올라온 뒤에는 행사 날짜를 바꿀 수 없어요';

// What the event room shows about moving the date: the control, the reason it is fixed, or
// nothing for someone who could never move it.
export function eventDateControl(createdByMe: boolean, canChange: boolean): 'change' | 'fixed' | 'none' {
  if (canChange) return 'change';
  return createdByMe ? 'fixed' : 'none';
}
