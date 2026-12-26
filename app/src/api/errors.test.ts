import { ApiError, serverMessage } from './errors';

it("shows the server's sentence when it sent one", () => {
  const locked = new ApiError(429, 'RATE_LIMITED', '시도가 너무 많아요. 10분 뒤에 다시 시도해 주세요.');
  expect(serverMessage(locked)).toBe(locked.message);
});

it('falls back to our own sentence without one', () => {
  expect(serverMessage(new ApiError(429, 'RATE_LIMITED'))).toContain('요청이 잠시 몰렸어요');
  expect(serverMessage(new Error('boom'))).toContain('문제가 생겼어요');
});
