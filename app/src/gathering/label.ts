import type { Gathering } from '../api/types';

// Gatherings are dated by the Korean calendar, like the names the server gives them,
// whatever time zone the phone is in.
const KOREA_OFFSET_MS = 9 * 60 * 60 * 1000;
const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'];

export function inKorea(iso: string | number): Date {
  // Shifted so the UTC getters read Korean wall-clock time.
  return new Date(new Date(iso).getTime() + KOREA_OFFSET_MS);
}

// "12월 1일 (화)". The year is added only when it is not this year: "2025년 12월 1일 (월)".
export function gatheringDate(startedAt: string, now: number = Date.now()): string {
  const day = inKorea(startedAt);
  const year = day.getUTCFullYear() === inKorea(now).getUTCFullYear() ? '' : `${day.getUTCFullYear()}년 `;
  return `${year}${day.getUTCMonth() + 1}월 ${day.getUTCDate()}일 (${WEEKDAYS[day.getUTCDay()]})`;
}

// "3번째 모임": the gathering's place among the room's gatherings.
export function gatheringOrdinal(number: number): string {
  return `${number}번째 모임`;
}

// "3번째 모임 · 12월 1일 (화)": tells apart the albums of one room.
export function gatheringLabel(gathering: Pick<Gathering, 'number' | 'startedAt'>, now?: number): string {
  return `${gatheringOrdinal(gathering.number)} · ${gatheringDate(gathering.startedAt, now)}`;
}

// The line under a gathering's name. A gathering nobody named is called "3번째 모임" by the
// server, so the ordinal is left out there and only the date is shown.
export function gatheringCaption(
  gathering: Pick<Gathering, 'name' | 'number' | 'startedAt'>,
  now?: number,
): string {
  return gathering.name === gatheringOrdinal(gathering.number)
    ? gatheringDate(gathering.startedAt, now)
    : gatheringLabel(gathering, now);
}
