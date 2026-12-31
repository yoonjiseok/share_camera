import { createApiClient, REFRESH_BUSY_MS, REFRESH_RETRY_MS } from './client';
import { ApiError } from './errors';
import { API_TIMEOUT_MS } from '../constants';
import type { Session, User } from './types';

// Cast: compiles whether or not the generated User still has fields the app no longer uses.
const user = {
  id: 'u1',
  nickname: '나나',
  profileColor: '#F3D3DC',
  ageConfirmed: true,
  kakaoLinked: false,
} as User;

function json(status: number, body?: unknown): Response {
  const response = { status, ok: status >= 200 && status < 300, json: async () => body, clone: () => response };
  return response as unknown as Response;
}

const unauthorized = () => json(401, { code: 'UNAUTHORIZED', message: 'expired' });
const busy = () => json(401, { code: 'REFRESH_RETRY', message: 'soon' });
const session = (accessToken: string): Session => ({ accessToken, user });

type Call = { method: string; path: string; headers: Record<string, string>; init: RequestInit };

// Fake server. `refresh` answers the refresh calls in order (the last one repeats);
// other calls succeed only with the access token `valid`.
function setup({ refresh, valid = 'access-1' }: { refresh: (() => Response | Promise<Response>)[]; valid?: string }) {
  const calls: Call[] = [];
  const server = { valid };
  let refreshes = 0;
  const fetchFn = (async (url: string, init: RequestInit) => {
    const path = url.replace('https://api.test', '');
    const headers = init.headers as Record<string, string>;
    calls.push({ method: init.method as string, path, headers, init });
    if (path === '/v1/auth/refresh') return refresh[Math.min(refreshes++, refresh.length - 1)]();
    if (path === '/v1/auth/logout') return json(204);
    if (headers.Authorization !== `Bearer ${server.valid}`) return unauthorized();
    return json(200, { rooms: [] });
  }) as unknown as typeof fetch;
  const onSession = jest.fn();
  const onSessionEnded = jest.fn();
  const wait = jest.fn(async () => {});
  const client = createApiClient({ baseUrl: 'https://api.test', onSession, onSessionEnded, fetchFn, wait });
  const count = (path: string) => calls.filter((call) => call.path === path).length;
  return { client, calls, count, server, onSession, onSessionEnded, wait };
}

const ok = (token: string) => () => json(200, session(token));

describe('api client session', () => {
  it('restores from the cookie with credentials and the CSRF header, and no body', async () => {
    const { client, calls, onSession } = setup({ refresh: [ok('access-1')] });

    await expect(client.restore()).resolves.toEqual(session('access-1'));

    expect(calls[0].init).toMatchObject({ method: 'POST', credentials: 'include' });
    expect(calls[0].init.body).toBeUndefined();
    expect(calls[0].headers['X-Requested-With']).toBeTruthy();
    expect(onSession).toHaveBeenCalledWith(session('access-1'));
    await client.request('GET', '/v1/rooms');
    expect(calls[1].headers.Authorization).toBe('Bearer access-1');
  });

  it('shares one refresh between parallel requests', async () => {
    const { client, count } = setup({ refresh: [ok('access-1')] });

    await Promise.all([1, 2, 3].map(() => client.request('GET', '/v1/rooms')));

    expect(count('/v1/auth/refresh')).toBe(1);
    expect(count('/v1/rooms')).toBe(3);
  });

  it('refreshes once when the access token ran out under parallel requests', async () => {
    const { client, count, server } = setup({ refresh: [ok('access-1'), ok('access-2')] });
    await client.restore();
    server.valid = 'access-2';

    await expect(Promise.all([1, 2, 3].map(() => client.request('GET', '/v1/rooms')))).resolves.toHaveLength(3);

    expect(count('/v1/auth/refresh')).toBe(2);
  });

  it('retries a refused refresh once, for a tab that lost the race', async () => {
    const { client, count, wait, onSessionEnded } = setup({ refresh: [unauthorized, ok('access-1')] });

    await expect(client.restore()).resolves.toEqual(session('access-1'));

    expect(wait).toHaveBeenCalledWith(REFRESH_RETRY_MS);
    expect(count('/v1/auth/refresh')).toBe(2);
    expect(onSessionEnded).not.toHaveBeenCalled();
  });

  it('keeps asking while the server says the token was just exchanged', async () => {
    const { client, count, wait, onSessionEnded } = setup({ refresh: [busy, busy, busy, busy, ok('access-1')] });

    await expect(client.restore()).resolves.toEqual(session('access-1'));

    expect(count('/v1/auth/refresh')).toBe(5);
    expect(wait).toHaveBeenCalledWith(REFRESH_BUSY_MS);
    expect(onSessionEnded).not.toHaveBeenCalled();
  });

  it('does not sign out when the exchange stays undecided', async () => {
    const { client, onSessionEnded } = setup({ refresh: [ok('access-1'), busy] });
    await client.restore();

    await expect(client.restore()).rejects.toMatchObject({ code: 'REFRESH_RETRY' });
    expect(onSessionEnded).not.toHaveBeenCalled();
  });

  it('is signed out after two refusals, and says so only when there was a session', async () => {
    const visitor = setup({ refresh: [unauthorized] });
    await expect(visitor.client.restore()).resolves.toBeNull();
    expect(visitor.count('/v1/auth/refresh')).toBe(2);
    expect(visitor.onSessionEnded).not.toHaveBeenCalled();

    const member = setup({ refresh: [ok('access-1'), unauthorized] });
    await member.client.restore();
    member.server.valid = 'gone';
    await expect(member.client.request('GET', '/v1/rooms')).rejects.toMatchObject({ status: 401 });
    expect(member.onSessionEnded).toHaveBeenCalledTimes(1);
  });

  it('keeps the session when the refresh fails for another reason', async () => {
    const { client, server, onSessionEnded } = setup({
      refresh: [
        ok('access-1'),
        () => {
          throw new TypeError('offline');
        },
        ok('access-2'),
      ],
    });
    await client.restore();
    server.valid = 'access-2';

    await expect(client.request('GET', '/v1/rooms')).rejects.toMatchObject({ code: 'NETWORK' });
    expect(onSessionEnded).not.toHaveBeenCalled();
    await expect(client.request('GET', '/v1/rooms')).resolves.toEqual({ rooms: [] });
  });

  it('does not let a refresh that was on its way overwrite a newer session', async () => {
    let answer: (response: Response) => void = () => {};
    const { client, calls, onSession, server } = setup({
      refresh: [() => new Promise<Response>((resolve) => (answer = resolve))],
      valid: 'joined',
    });
    const pending = client.restore();
    client.setAccessToken('joined');
    answer(json(200, session('stale')));

    await expect(pending).resolves.toBeNull();
    expect(onSession).not.toHaveBeenCalled();
    await client.request('GET', '/v1/rooms');
    expect(calls.at(-1)?.headers.Authorization).toBe(`Bearer ${server.valid}`);
  });

  it('logs out on the server and forgets the access token', async () => {
    const { client, calls } = setup({ refresh: [ok('access-1'), unauthorized] });
    await client.restore();

    await client.logout();

    const logout = calls.find((call) => call.path === '/v1/auth/logout');
    expect(logout?.init.credentials).toBe('include');
    expect(logout?.headers['X-Requested-With']).toBeTruthy();
    await expect(client.request('GET', '/v1/rooms')).rejects.toBeInstanceOf(ApiError);
  });

  it('does not attach a token or refresh for public endpoints', async () => {
    const { client, calls } = setup({ refresh: [ok('access-1')], valid: 'x' });

    await client.request('GET', '/v1/invites/abc', { auth: false }).catch(() => {});

    expect(calls.map((call) => call.path)).toEqual(['/v1/invites/abc']);
    expect(calls[0].headers.Authorization).toBeUndefined();
  });
});

describe('a request never changes hands', () => {
  const other = () => json(200, { accessToken: 'access-2', user: { ...user, id: 'u2' } });

  it('is not replayed when the refreshed session is another participant’s', async () => {
    const { client, count, server } = setup({ refresh: [ok('access-1'), other] });
    await client.restore();
    server.valid = 'access-2';

    await expect(client.request('POST', '/v1/rooms')).rejects.toMatchObject({ code: 'OTHER_PARTICIPANT' });
    expect(count('/v1/rooms')).toBe(1);
  });

  it('is not sent at all when it was made for somebody else', async () => {
    const { client, count } = setup({ refresh: [ok('access-1')] });
    await client.restore();
    client.setAccessToken('access-1', 'u2');

    await expect(client.request('POST', '/v1/rooms', { as: 'u1' })).rejects.toMatchObject({ code: 'OTHER_PARTICIPANT' });
    expect(count('/v1/rooms')).toBe(0);
  });
});

describe('the time limit', () => {
  // A request or a body that only ends when it is aborted.
  const hang = (signal: AbortSignal) =>
    new Promise<never>((_, reject) => signal.addEventListener('abort', () => reject(new Error('aborted'))));
  const flush = () => new Promise((resolve) => setImmediate(resolve));

  function timed(fetchFn: (url: string, init: RequestInit) => Promise<Response>) {
    const timers: { expire: () => void; ms: number; cancelled: boolean }[] = [];
    const onSessionEnded = jest.fn();
    const client = createApiClient({
      baseUrl: 'https://api.test',
      onSession: jest.fn(),
      onSessionEnded,
      fetchFn: fetchFn as unknown as typeof fetch,
      wait: async () => {},
      deadline: (expire, ms) => {
        const timer = { expire, ms, cancelled: false };
        timers.push(timer);
        return () => void (timer.cancelled = true);
      },
    });
    return { client, timers, onSessionEnded };
  }

  it('turns a request that hangs into a network error', async () => {
    const { client, timers } = timed((_, init) => hang(init.signal as AbortSignal));
    const request = client.request('GET', '/v1/invites/abc', { auth: false });
    const refused = expect(request).rejects.toMatchObject({ status: 0, code: 'NETWORK' });
    expect(timers[0].ms).toBe(API_TIMEOUT_MS);
    timers[0].expire();
    await refused;
  });

  it.each([200, 401])('covers a %i answer whose body never arrives, without signing out', async (status) => {
    let calls = 0;
    const { client, timers, onSessionEnded } = timed(async (_, init) => {
      if ((calls += 1) === 1) return json(200, session('access-1'));
      return { status, ok: status === 200, json: () => hang(init.signal as AbortSignal) } as unknown as Response;
    });
    await client.restore();
    const refused = expect(client.restore()).rejects.toMatchObject({ code: 'NETWORK' });
    await flush();
    timers[1].expire();
    // A refused refresh is asked twice.
    await flush();
    timers[2]?.expire();
    await refused;
    expect(onSessionEnded).not.toHaveBeenCalled();
  });

  it('is lifted once the answer is in', async () => {
    const { client, timers } = timed(async () => json(200, {}));
    await client.request('GET', '/v1/invites/abc', { auth: false });
    expect(timers).toMatchObject([{ cancelled: true }]);
  });
});

describe('calls that also need the cookie', () => {
  it('sends the access token, the cookie and the CSRF header', async () => {
    const { client, calls } = setup({ refresh: [ok('access-1')] });
    await client.restore();

    await client.request('POST', '/v1/auth/logout-others', { cookie: true });
    await client.request('GET', '/v1/rooms');

    expect(calls[1].init.credentials).toBe('include');
    expect(calls[1].headers).toMatchObject({ Authorization: 'Bearer access-1', 'X-Requested-With': 'sharecamera' });
    expect(calls[2].headers['X-Requested-With']).toBeUndefined();
  });
});
