import { ApiError, errorMessage } from '../api/errors';
import { cleanNickname, isNicknameTaken } from './nickname';

it('trims and joins runs of spaces, Unicode ones included', () => {
  expect(cleanNickname(' \u3000Lee \u00A0  Ann ')).toBe('Lee Ann');
  expect(cleanNickname('\u00A0 ')).toBe('');
});

it('knows a taken nickname from other refusals', () => {
  expect(isNicknameTaken(new ApiError(409, 'NICKNAME_TAKEN'))).toBe(true);
  expect(isNicknameTaken(new ApiError(409, 'ROOM_FULL'))).toBe(false);
  expect(isNicknameTaken(new Error('NICKNAME_TAKEN'))).toBe(false);
  expect(errorMessage(new ApiError(409, 'NICKNAME_TAKEN'))).toBe('이 방에서 이미 쓰는 이름이에요. 다른 이름을 넣어 주세요.');
});
