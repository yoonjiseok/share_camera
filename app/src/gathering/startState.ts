import type { RoomDetail } from '../api/types';

export const DAILY_START_USED = '오늘 모임은 이미 열었어요. 내일 다시 시작할 수 있어요';

// A free room starts one gathering a day. The server says so in advance; an open gathering
// and an event room have no start button to begin with.
export function dailyStartUsed(room: Pick<RoomDetail, 'gatheringStartBlock'>): boolean {
  return room.gatheringStartBlock === 'FREE_ROOM_DAILY_LIMIT';
}
