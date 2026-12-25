import { ApiError } from './errors';
import type { ApiErrorCode, TokenPair } from './types';

export type TokenStore = {
  get(): Promise<TokenPair | null>;
  set(tokens: TokenPair): Promise<void>;
  clear(): Promise<void>;
};

type ClientOptions = {
  baseUrl: string;
  tokenStore: TokenStore;
  // Called after the refresh token was rejected and stored tokens were cleared.
  onSessionExpired: () => void;
  fetchFn?: typeof fetch;
};

type RequestOptions = {
  body?: unknown;
  // false for login, refresh and invite preview.
  auth?: boolean;
};

export type ApiClient = {
  request<T>(method: string, path: string, options?: RequestOptions): Promise<T>;
};

export function createApiClient({
  baseUrl,
  tokenStore,
  onSessionExpired,
  fetchFn = fetch,
}: ClientOptions): ApiClient {
  let refreshing: Promise<TokenPair | null> | null = null;

  async function send(method: string, path: string, body: unknown, accessToken?: string) {
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (accessToken) headers.Authorization = `Bearer ${accessToken}`;
    try {
      return await fetchFn(`${baseUrl}${path}`, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
      });
    } catch {
      throw new ApiError(0, 'NETWORK');
    }
  }

  async function toError(response: Response): Promise<ApiError> {
    let code: ApiErrorCode | 'UNKNOWN' = response.status === 401 ? 'UNAUTHORIZED' : 'UNKNOWN';
    let message: string | undefined;
    try {
      const data = (await response.json()) as { code?: ApiErrorCode; message?: string };
      if (data.code) code = data.code;
      message = data.message;
    } catch {
      // Body was not JSON; keep the status-based code.
    }
    return new ApiError(response.status, code, message);
  }

  async function parse<T>(response: Response): Promise<T> {
    if (!response.ok) throw await toError(response);
    if (response.status === 204) return undefined as T;
    return (await response.json()) as T;
  }

  // Returns new tokens, or null when the refresh token itself was rejected.
  // Concurrent callers share one refresh because the server rotates refresh tokens.
  function refresh(refreshToken: string): Promise<TokenPair | null> {
    refreshing ??= (async () => {
      try {
        const response = await send('POST', '/v1/auth/refresh', { refreshToken });
        if (response.status === 401 || response.status === 403) {
          await tokenStore.clear();
          onSessionExpired();
          return null;
        }
        const tokens = await parse<TokenPair>(response);
        await tokenStore.set(tokens);
        return tokens;
      } finally {
        refreshing = null;
      }
    })();
    return refreshing;
  }

  async function request<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
    const { body, auth = true } = options;
    if (!auth) return parse<T>(await send(method, path, body));

    const tokens = await tokenStore.get();
    if (!tokens) throw new ApiError(401, 'UNAUTHORIZED');

    const response = await send(method, path, body, tokens.accessToken);
    if (response.status !== 401) return parse<T>(response);

    // Another request may have refreshed already while this one was in flight.
    const current = await tokenStore.get();
    const next =
      current && current.accessToken !== tokens.accessToken
        ? current
        : await refresh((current ?? tokens).refreshToken);
    if (!next) throw new ApiError(401, 'UNAUTHORIZED');

    return parse<T>(await send(method, path, body, next.accessToken));
  }

  return { request };
}
