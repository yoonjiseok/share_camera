import { ApiError } from './errors';
import type { ApiErrorCode, Session } from './types';
import { API_TIMEOUT_MS } from '../constants';

type ClientOptions = {
  baseUrl: string;
  // A refresh returned a session (page load, or an access token that ran out).
  onSession: (session: Session) => void;
  // The server no longer accepts the refresh cookie of a session this page was using.
  onSessionEnded: () => void;
  fetchFn?: typeof fetch;
  wait?: (ms: number) => Promise<void>;
  // Runs `expire` after `ms`; returns a function that cancels it.
  deadline?: (expire: () => void, ms: number) => () => void;
};

type RequestOptions = {
  body?: unknown;
  // false for joining, logging in and the invite preview.
  auth?: boolean;
  // The participant this request is for: it is not sent under anybody else's session.
  as?: string;
  // For the few calls the server takes long over.
  timeoutMs?: number;
  // For a signed-in call that the server also checks the refresh cookie of.
  cookie?: boolean;
};

// An answer with its body already read, inside the time limit.
type Reply = { status: number; ok: boolean; data?: unknown; unreadable?: unknown };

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
// `REFRESH_RETRY`: asked again until the server's grace (10 s) is certainly over.
export const REFRESH_BUSY_MS = 1500;
export const REFRESH_BUSY_TRIES = 10;
// Required by the server on the cookie endpoints: another site cannot send it (CSRF).
const CSRF_HEADER = { 'X-Requested-With': 'sharecamera' };

export function createApiClient({
  baseUrl,
  onSession,
  onSessionEnded,
  fetchFn = fetch,
  wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
  deadline = (expire, ms) => {
    const timer = setTimeout(expire, ms);
    return () => clearTimeout(timer);
  },
}: ClientOptions): ApiClient {
  // In memory only. What survives a reload is the HttpOnly cookie, which scripts cannot read.
  let accessToken: string | null = null;
  // Whose session that is.
  let sessionUser: string | null = null;
  // Counts sessions set from outside, so a refresh that was already on its way cannot
  // overwrite a newer one.
  let generation = 0;
  let refreshing: Promise<Session | null> | null = null;

  async function send(
    method: string,
    path: string,
    body?: unknown,
    extra?: Record<string, string>,
    timeoutMs: number = API_TIMEOUT_MS,
  ): Promise<Reply> {
    const headers: Record<string, string> = { Accept: 'application/json', ...extra };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    // A request can hang for good after a network switch.
    const abort = new AbortController();
    const cancel = deadline(() => abort.abort(), timeoutMs);
    try {
      const response = await fetchFn(`${baseUrl}${path}`, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
        // The session cookie travels with the calls that set or use it.
        credentials: 'include',
        signal: abort.signal,
      });
      const reply: Reply = { status: response.status, ok: response.ok };
      if (response.status !== 204) {
        try {
          reply.data = await response.json();
        } catch (error) {
          // Cut off by the time limit, which says nothing about the answer.
          if (abort.signal.aborted) throw error;
          reply.unreadable = error;
        }
      }
      return reply;
    } catch {
      throw new ApiError(0, 'NETWORK');
    } finally {
      cancel();
    }
  }

  function toError({ status, data }: Reply): ApiError {
    // No data: the body was not JSON; keep the status-based code.
    const body = (data ?? {}) as { code?: ApiErrorCode; message?: string };
    return new ApiError(status, body.code || (status === 401 ? 'UNAUTHORIZED' : 'UNKNOWN'), body.message);
  }

  function parse<T>(reply: Reply): T {
    if (!reply.ok) throw toError(reply);
    if (reply.unreadable) throw reply.unreadable;
    return reply.data as T;
  }

  const isBusy = (reply: Reply) =>
    reply.status === 401 && (reply.data as { code?: string } | undefined)?.code === 'REFRESH_RETRY';

  async function runRefresh(): Promise<Session | null> {
    const startedAt = generation;
    const post = () => send('POST', '/v1/auth/refresh', undefined, CSRF_HEADER);
    let response = await post();
    if (response.status === 401) {
      await wait(REFRESH_RETRY_MS);
      response = await post();
    }
    // The cookie's token was exchanged seconds ago and the answer may never have arrived
    // (weak network, page closed). The server takes it again once its short grace is over.
    for (let tries = 0; tries < REFRESH_BUSY_TRIES && isBusy(response); tries++) {
      await wait(REFRESH_BUSY_MS);
      response = await post();
    }
    if (startedAt !== generation) return null;
    // Still undecided: not a sign-out. The caller sees an error and can try again.
    if (isBusy(response)) throw new ApiError(401, 'REFRESH_RETRY');
    if (startedAt !== generation) return null;
    if (response.status === 401) {
      const had = accessToken !== null;
      accessToken = null;
      sessionUser = null;
      if (had) onSessionEnded();
      return null;
    }
    // Anything else (server error, rate limit) says nothing about the session.
    const session = parse<Session>(response);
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
    const { body, auth = true, as, timeoutMs, cookie = false } = options;
    if (!auth) return parse<T>(await send(method, path, body));

    const authorized = (token: string) =>
      send(method, path, body, { Authorization: `Bearer ${token}`, ...(cookie ? CSRF_HEADER : {}) }, timeoutMs);
    // A refresh on its way is about to replace the cookie this call would carry.
    if (cookie) await refreshing?.catch(() => {});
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
    parse<void>(await send('POST', '/v1/auth/logout', undefined, CSRF_HEADER));
    setAccessToken(null);
  }

  return { request, restore, setAccessToken, logout };
}
