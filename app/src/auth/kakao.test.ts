import { authorizeUrl, invitedCode, inviteNext, randomState, readCallback, rememberState } from './kakao';

function memory() {
  const items = new Map<string, string>();
  return {
    getItem: (key: string) => items.get(key) ?? null,
    setItem: (key: string, value: string) => void items.set(key, value),
    removeItem: (key: string) => void items.delete(key),
  };
}

describe('Kakao callback state', () => {
  it('accepts the answer to the login this tab started, once', () => {
    const store = memory();
    rememberState(store, 'abc', 'createRoom');

    expect(readCallback('?code=c1&state=abc', store)).toEqual({ type: 'ok', code: 'c1', next: 'createRoom' });
    expect(readCallback('?code=c1&state=abc', store)).toEqual({ type: 'invalid' });
  });

  it('rejects a callback with another or no state', () => {
    const store = memory();
    rememberState(store, 'abc', 'settings');

    expect(readCallback('?code=attacker&state=other', store)).toEqual({ type: 'invalid' });
    expect(readCallback('?code=attacker', store)).toEqual({ type: 'invalid' });
    expect(readCallback('?code=attacker&state=', store)).toEqual({ type: 'invalid' });
    // The real answer still works afterwards.
    expect(readCallback('?code=mine&state=abc', store)).toMatchObject({ type: 'ok', code: 'mine' });
  });

  it('rejects any callback when this tab started no login', () => {
    expect(readCallback('?code=attacker&state=abc', memory())).toEqual({ type: 'invalid' });
  });

  it('tells a cancelled login apart', () => {
    const store = memory();
    rememberState(store, 'abc', 'home');

    expect(readCallback('?error=access_denied&state=abc', store)).toEqual({ type: 'cancelled', next: 'home' });
  });

  it('makes a different unguessable state each time', () => {
    expect(randomState()).toMatch(/^[0-9a-f]{32}$/);
    expect(randomState()).not.toBe(randomState());
  });

  it('asks Kakao for a code with the client id, redirect address and state', () => {
    const url = new URL(authorizeUrl('<KAKAO_REST_API_KEY>', 'https://site.test/auth/kakao', 'abc'));

    expect(url.origin + url.pathname).toBe('https://kauth.kakao.com/oauth/authorize');
    expect(Object.fromEntries(url.searchParams)).toEqual({
      client_id: '<KAKAO_REST_API_KEY>',
      redirect_uri: 'https://site.test/auth/kakao',
      response_type: 'code',
      state: 'abc',
    });
  });
});

describe('logging in from an invite link', () => {
  it('carries the invite code through the round trip, behind the same state check', () => {
    const store = memory();
    rememberState(store, 'abc', inviteNext('Inv1te-code_9'));

    expect(readCallback('?code=attacker&state=other', store)).toEqual({ type: 'invalid' });
    const callback = readCallback('?code=c1&state=abc', store);
    expect(callback.type === 'ok' && invitedCode(callback.next)).toBe('Inv1te-code_9');
  });

  it('only returns something that is an invite code', () => {
    expect(invitedCode('home')).toBeNull();
    expect(invitedCode('settings')).toBeNull();
    expect(invitedCode(inviteNext('../settings'))).toBeNull();
    expect(invitedCode(inviteNext(''))).toBeNull();
  });
});
