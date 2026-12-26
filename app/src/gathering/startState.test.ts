import { dailyStartUsed } from './startState';

it("closes the start button only when today's start of a free room is used up", () => {
  expect(dailyStartUsed({ gatheringStartBlock: 'FREE_ROOM_DAILY_LIMIT' })).toBe(true);
  expect(dailyStartUsed({ gatheringStartBlock: null })).toBe(false);
  expect(dailyStartUsed({ gatheringStartBlock: 'GATHERING_ALREADY_OPEN' })).toBe(false);
  expect(dailyStartUsed({ gatheringStartBlock: 'PREPAID_GATHERING_FIXED' })).toBe(false);
});
