import { ApiError } from '../api/errors';
import { enterWithoutSession, SessionNicknameTaken } from './enter';

const room = { id: 'r1' };
const body = { nickname: 'a', profileColor: '#FFFFFF', ageConfirmed: true as const };

function deps(session: object | null) {
  return {
    restoreSession: jest.fn(async () => session as never),
    joinAsGuest: jest.fn(async () => ({ room, user: { id: 'new' } }) as never),
    acceptInvite: jest.fn(async () => room as never),
  };
}

it('joins as a new participant only when the browser has no session', async () => {
  const fake = deps(null);
  expect((await enterWithoutSession(fake, 'code', body)).user).toEqual({ id: 'new' });
  expect(fake.acceptInvite).not.toHaveBeenCalled();
});

it('accepts with a session made meanwhile, never joining', async () => {
  const fake = deps({ user: { id: 'u1' } });
  expect(await enterWithoutSession(fake, 'code', body)).toEqual({ room, user: null });
  expect(fake.joinAsGuest).not.toHaveBeenCalled();
});

it('tells a taken name of the other session from one typed here', async () => {
  const taken = new ApiError(409, 'NICKNAME_TAKEN');
  const signedIn = deps({ user: { id: 'u1' } });
  signedIn.acceptInvite.mockRejectedValue(taken);
  await expect(enterWithoutSession(signedIn, 'code', body)).rejects.toBeInstanceOf(SessionNicknameTaken);

  const guest = deps(null);
  guest.joinAsGuest.mockRejectedValue(taken);
  await expect(enterWithoutSession(guest, 'code', body)).rejects.toBe(taken);
});

it('does not join when the session cannot be checked', async () => {
  const fake = deps(null);
  fake.restoreSession.mockRejectedValue(new Error('offline'));
  await expect(enterWithoutSession(fake, 'code', body)).rejects.toThrow('offline');
  expect(fake.joinAsGuest).not.toHaveBeenCalled();
});
