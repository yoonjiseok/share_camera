import { createApiClient, type TokenStore } from './client';
import { ApiError } from './errors';
import type { TokenPair } from './types';

function memoryStore(initial: TokenPair | null): TokenStore & { current: TokenPair | null } {
  const store = {
    current: initial,
    get: async () => store.current,
    set: async (tokens: TokenPair) => {
      store.current = tokens;
    },
    clear: async () => {
      store.current = null;
    },
  };
  return store;
}

function json(status: number, body?: unknown): Response {
  return {
    status,
    ok: status >= 200 && status < 300,
    json: async () => body,
  } as Response;
}

type Call = { path: string; authorization?: string; body?: unknown };

// Fake server: accepts only `validAccess`; refresh swaps old tokens for new ones.
function fakeServer(options: { validAccess: string; refreshOk: boolean }) {
  const calls: Call[] = [];
  const fetchFn = (async (url: string, init: RequestInit) => {
    const path = url.replace('https://api.test', '');
    const headers = init.headers as Record<string, string>;
    const body = init.body ? JSON.parse(init.body as string) : undefined;
    calls.push({ path, authorization: headers.Authorization, body });
    if (path === '/v1/auth/refresh') {
      return options.refreshOk
        ? json(200, { accessToken: options.validAccess, refreshToken: 'refresh-2' })
        : json(401, { code: 'UNAUTHORIZED', message: 'expired' });
    }
    if (headers.Authorization !== `Bearer ${options.validAccess}`) {
      return json(401, { code: 'UNAUTHORIZED', message: 'expired' });
    }
    return json(200, { rooms: [] });
  }) as unknown as typeof fetch;
  return { calls, fetchFn };
}

const oldTokens = { accessToken: 'access-1', refreshToken: 'refresh-1' };

describe('api client token refresh', () => {
  it('refreshes on 401, stores the new tokens and retries the request', async () => {
    const tokenStore = memoryStore(oldTokens);
    const server = fakeServer({ validAccess: 'access-2', refreshOk: true });
    const onSessionExpired = jest.fn();
    const client = createApiClient({
      baseUrl: 'https://api.test',
      tokenStore,
      onSessionExpired,
      fetchFn: server.fetchFn,
    });

    await expect(client.request('GET', '/v1/rooms')).resolves.toEqual({ rooms: [] });

    expect(server.calls).toEqual([
      { path: '/v1/rooms', authorization: 'Bearer access-1', body: undefined },
      { path: '/v1/auth/refresh', authorization: undefined, body: { refreshToken: 'refresh-1' } },
      { path: '/v1/rooms', authorization: 'Bearer access-2', body: undefined },
    ]);
    expect(tokenStore.current).toEqual({ accessToken: 'access-2', refreshToken: 'refresh-2' });
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('shares one refresh between concurrent requests', async () => {
    const tokenStore = memoryStore(oldTokens);
    const server = fakeServer({ validAccess: 'access-2', refreshOk: true });
    const client = createApiClient({
      baseUrl: 'https://api.test',
      tokenStore,
      onSessionExpired: jest.fn(),
      fetchFn: server.fetchFn,
    });

    await Promise.all([
      client.request('GET', '/v1/rooms'),
      client.request('GET', '/v1/rooms'),
      client.request('GET', '/v1/rooms'),
    ]);

    expect(server.calls.filter((call) => call.path === '/v1/auth/refresh')).toHaveLength(1);
  });

  it('clears tokens and reports session expiry when the refresh token is rejected', async () => {
    const tokenStore = memoryStore(oldTokens);
    const server = fakeServer({ validAccess: 'access-2', refreshOk: false });
    const onSessionExpired = jest.fn();
    const client = createApiClient({
      baseUrl: 'https://api.test',
      tokenStore,
      onSessionExpired,
      fetchFn: server.fetchFn,
    });

    await expect(client.request('GET', '/v1/rooms')).rejects.toMatchObject({
      status: 401,
      code: 'UNAUTHORIZED',
    });
    expect(tokenStore.current).toBeNull();
    expect(onSessionExpired).toHaveBeenCalledTimes(1);
  });

  it('keeps tokens when the refresh call fails for a network reason', async () => {
    const tokenStore = memoryStore(oldTokens);
    const onSessionExpired = jest.fn();
    const fetchFn = (async (url: string) => {
      if (url.endsWith('/v1/auth/refresh')) throw new TypeError('Network request failed');
      return json(401, { code: 'UNAUTHORIZED', message: 'expired' });
    }) as unknown as typeof fetch;
    const client = createApiClient({ baseUrl: 'https://api.test', tokenStore, onSessionExpired, fetchFn });

    await expect(client.request('GET', '/v1/rooms')).rejects.toMatchObject({ code: 'NETWORK' });
    expect(tokenStore.current).toEqual(oldTokens);
    expect(onSessionExpired).not.toHaveBeenCalled();
  });

  it('does not attach a token or refresh for unauthenticated endpoints', async () => {
    const tokenStore = memoryStore(oldTokens);
    const calls: Call[] = [];
    const fetchFn = (async (url: string, init: RequestInit) => {
      calls.push({ path: url, authorization: (init.headers as Record<string, string>).Authorization });
      return json(404, { code: 'INVITE_INVALID', message: 'gone' });
    }) as unknown as typeof fetch;
    const client = createApiClient({
      baseUrl: 'https://api.test',
      tokenStore,
      onSessionExpired: jest.fn(),
      fetchFn,
    });

    const error: unknown = await client
      .request('GET', '/v1/invites/abc', { auth: false })
      .catch((e: unknown) => e);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 404, code: 'INVITE_INVALID' });
    expect(calls).toEqual([{ path: 'https://api.test/v1/invites/abc', authorization: undefined }]);
  });
});
