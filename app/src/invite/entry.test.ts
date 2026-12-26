import { ApiError, errorMessage } from '../api/errors';
import { SessionNicknameTaken } from './enter';
import { nextGuestStep, refusal } from './entry';

describe('entering without a login', () => {
  it('warns between the choice and the form', () => {
    expect(nextGuestStep('choose')).toBe('notice');
    expect(nextGuestStep('notice')).toBe('form');
  });

  it('does not warn again once on the form', () => {
    expect(nextGuestStep('form')).toBe('form');
  });
});

describe('why entering was refused', () => {
  const error = (status: number, code: ApiError['code'], message?: string) => new ApiError(status, code, message);

  it('asks for another name, on the form or on its own step', () => {
    const taken = error(409, 'NICKNAME_TAKEN');
    expect(refusal(taken, false)).toEqual({ type: 'nickname', message: errorMessage(taken) });
    expect(refusal(taken, true)).toEqual({ type: 'sameName', message: errorMessage(taken) });
    expect(refusal(new SessionNicknameTaken(), false)).toEqual({ type: 'sameName', message: null });
  });

  it('closes the screen for a dead link or a kicked participant', () => {
    expect(refusal(error(404, 'NOT_FOUND'), true)).toEqual({ type: 'gone' });
    expect(refusal(error(409, 'INVITE_INVALID'), false)).toEqual({ type: 'gone' });
    expect(refusal(error(403, 'KICKED_FROM_ROOM'), true)).toEqual({ type: 'kicked' });
  });

  it('asks for the age confirmation on the form', () => {
    expect(refusal(error(403, 'AGE_NOT_CONFIRMED'), true).type).toBe('ageNeeded');
  });

  it('says why under the button', () => {
    expect(refusal(error(409, 'ROOM_FULL'), true)).toEqual({
      type: 'notice',
      message: '방 인원이 가득 찼어요. 방을 만든 사람에게 알려 주세요.',
    });
    expect(refusal(error(429, 'RATE_LIMITED', '10분 뒤에 다시 시도해 주세요.'), false)).toEqual({
      type: 'notice',
      message: '10분 뒤에 다시 시도해 주세요.',
    });
    expect(refusal(error(0, 'NETWORK'), true)).toEqual({ type: 'notice', message: errorMessage(error(0, 'NETWORK')) });
  });
});
