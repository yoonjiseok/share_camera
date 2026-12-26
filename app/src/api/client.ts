import { ApiError } from './errors';
import type { ApiErrorCode, Session } from './types';

type ClientOptions = {
  baseUrl: string;
  // A refresh returned a session (page load, or an access token that ran out).
  onSession: (session: Session) => void;
  // The server no longer accepts the refresh cookie of a session this page was using.
  onSessionEnded: () => void;
  fetchFn?: typeof fetch;
  wait?: (ms: number) => Promise<void>;
};

type RequestOptions = {
  body?: unknown;
  // false for joining, logging in and the invite preview.
  auth?: boolean;
  // The participant this request is for: it is not sent under anybody else's session.
  as?: string;
};

export type ApiClient = {
  request<T>(method: string, path: string, options?: RequestOptions): Promise<T>;
  // New access token from the refresh cookie. Null: there is no session.
  restore(): Promise<Session | null>;
  // For calls whose answer starts a session (join, Kakao), and with null after withdrawal.
  setAccessToken(token: string | null, userId?: string): void;
  logout(): Promise<void>;
};

// Two tabs can refresh at the same moment; the loser gets 401 and, a moment later, has the
// cookie the winner received.
export const REFRESH_RETRY_MS = 300;
// Required by the server on the cookie endpoints: another site cannot send it (CSRF).
const CSRF_HEADER = { 'X-Requested-With': 'sharecamera' };

export function createApiClient({
  baseUrl,
  onSession,
  onSessionEnded,
  fetchFn = fetch,
  wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
}: ClientOptions): ApiClient {
  // In memory only. What survives a reload is the HttpOnly cookie, which scripts cannot read.
  let accessToken: string | null = null;
  // Whose session that is.
  let sessionUser: string | null = null;
  // Counts sessions set from outside, so a refresh that was already on its way cannot
  // overwrite a newer one.
  let generation = 0;
  let refreshing: Promise<Session | null> | null = null;

  async function send(method: string, path: string, body?: unknown, extra?: Record<string, string>) {
    const headers: Record<string, string> = { Accept: 'application/json', ...extra };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    try {
      return await fetchFn(`${baseUrl}${path}`, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        // The session cookie travels with the calls that set or use it.
        credentials: 'include',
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

  async function runRefresh(): Promise<Session | null> {
    const startedAt = generation;
    const post = () => send('POST', '/v1/auth/refresh', undefined, CSRF_HEADER);
    let response = await post();
    if (response.status === 401) {
      await wait(REFRESH_RETRY_MS);
      response = await post();
    }
    if (startedAt !== generation) return null;
    if (response.status === 401) {
      const had = accessToken !== null;
      accessToken = null;
      sessionUser = null;
      if (had) onSessionEnded();
      return null;
    }
    // Anything else (server error, rate limit) says nothing about the session.
    const session = await parse<Session>(response);
    if (startedAt !== generation) return null;
    accessToken = session.accessToken;
    sessionUser = session.user.id;
    onSession(session);
    return session;
  }

  // Concurrent callers share one refresh: the server replaces the cookie every time.
  function restore(): Promise<Session | null> {
    refreshing ??= runRefresh().finally(() => {
      refreshing = null;
    });
    return refreshing;
  }

  async function request<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
    const { body, auth = true, as } = options;
    if (!auth) return parse<T>(await send(method, path, body));

    const authorized = (token: string) => send(method, path, body, { Authorization: `Bearer ${token}` });
    if (accessToken === null) await restore();
    const used = accessToken;
    if (used === null) throw new ApiError(401, 'UNAUTHORIZED');
    const issuer = as ?? sessionUser;
    const sameParticipant = () => {
      if (issuer !== null && sessionUser !== null && issuer !== sessionUser) {
        throw new ApiError(401, 'OTHER_PARTICIPANT');
      }
    };
    sameParticipant();

    const response = await authorized(used);
    if (response.status !== 401) return parse<T>(response);

    // Another request may have refreshed already while this one was in flight.
    if (accessToken === used) await restore();
    if (accessToken === null) throw new ApiError(401, 'UNAUTHORIZED');
    // Another tab may have joined as someone else: never replay under that session.
    sameParticipant();
    return parse<T>(await authorized(accessToken));
  }

  function setAccessToken(token: string | null, userId?: string) {
    generation += 1;
    accessToken = token;
    sessionUser = token === null ? null : (userId ?? null);
  }

  async function logout(): Promise<void> {
    // A refresh still on its way would set a new cookie after the logout cleared it.
    await refreshing?.catch(() => {});
    await parse<void>(await send('POST', '/v1/auth/logout', undefined, CSRF_HEADER));
    setAccessToken(null);
  }

  return { request, restore, setAccessToken, logout };
}
