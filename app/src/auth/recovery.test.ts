import { ApiError } from '../api/errors';
import { recoveryFailure } from './recovery';

it('offers no further try after the daily block, with the sentence that says so', () => {
  const failure = recoveryFailure(new ApiError(429, 'RECOVERY_BLOCKED', '내일 다시 시도해 주세요.'));
  expect(failure).toEqual({ message: '내일 다시 시도해 주세요.', blocked: true });
  expect(recoveryFailure(new ApiError(429, 'RECOVERY_BLOCKED')).message).toContain('내일');
});

it('lets every other failure be tried again', () => {
  for (const code of ['UNAUTHORIZED', 'RATE_LIMITED', 'NETWORK'] as const) {
    expect(recoveryFailure(new ApiError(429, code)).blocked).toBe(false);
  }
});
