import { inviteNext, readCallback, rememberState } from '../auth/kakao';
import { acceptsOnReturn, clearKakaoReturn, KAKAO_CANCELLED, peekKakaoReturn, returnToInvite } from './kakaoReturn';

function tab() {
  const values = new Map<string, string>();
  return {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => void values.set(key, value),
    removeItem: (key: string) => void values.delete(key),
  };
}

beforeEach(clearKakaoReturn);

it('brings the invite code through the trip to Kakao, to be accepted', () => {
  const store = tab();
  rememberState(store, 'abc', inviteNext('Inv1te-code_9'));
  const callback = readCallback('?code=k&state=abc', store);
  if (callback.type !== 'ok') throw new Error(callback.type);

  expect(returnToInvite(callback.next, null)).toBe('/i/Inv1te-code_9');
  expect(peekKakaoReturn('Inv1te-code_9')).toEqual({ code: 'Inv1te-code_9', failure: null });
});

it('takes a cancelled login back to the invite with the reason', () => {
  const store = tab();
  rememberState(store, 'abc', inviteNext('Inv1te-code_9'));
  const callback = readCallback('?error=access_denied&state=abc', store);
  if (callback.type !== 'cancelled') throw new Error(callback.type);

  returnToInvite(callback.next, KAKAO_CANCELLED);
  expect(peekKakaoReturn('Inv1te-code_9')?.failure).toBe(KAKAO_CANCELLED);
});

it('is used once and only by its own invite', () => {
  returnToInvite(inviteNext('Inv1te-code_9'), null);
  expect(peekKakaoReturn('another-code_1')).toBeNull();
  clearKakaoReturn();
  expect(peekKakaoReturn('Inv1te-code_9')).toBeNull();
});

it('goes nowhere for other logins or a code that is not one', () => {
  expect(returnToInvite('settings', null)).toBeNull();
  expect(returnToInvite(inviteNext('../settings'), null)).toBeNull();
});

it('accepts on return only after a login that worked, with a finished profile', () => {
  const worked = { code: 'Inv1te-code_9', failure: null };
  expect(acceptsOnReturn(worked, true)).toBe(true);
  expect(acceptsOnReturn(worked, false)).toBe(false);
  expect(acceptsOnReturn({ ...worked, failure: KAKAO_CANCELLED }, true)).toBe(false);
  expect(acceptsOnReturn(null, true)).toBe(false);
});
