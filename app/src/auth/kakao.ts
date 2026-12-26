// Kakao's web authorization-code flow. The page leaves for Kakao and comes back on
// /auth/kakao; the random `state` kept in this tab ties the two together. Without that check
// a crafted callback link could attach this person's participant to someone else's Kakao
// account. Codes are never logged.
import { config } from '../config';
import { isInviteCode } from '../invite/link';
import { Alert } from '../ui/alert';

// Where to continue after coming back. `invite:{code}`: join that invite's room.
export type KakaoNext = 'home' | 'createRoom' | 'settings' | `invite:${string}`;

export const inviteNext = (code: string): KakaoNext => `invite:${code}`;

// The invite code to continue with, if that is what was asked for. Checked again here: it
// comes back out of web storage and goes into an address.
export function invitedCode(next: KakaoNext): string | null {
  const code = next.startsWith('invite:') ? next.slice('invite:'.length) : null;
  return isInviteCode(code) ? code : null;
}

export type KakaoCallback =
  | { type: 'ok'; code: string; next: KakaoNext }
  // Kakao sent the person back without a code (they cancelled or refused).
  | { type: 'cancelled'; next: KakaoNext }
  // Not the answer to a login this tab started.
  | { type: 'invalid' };

type Store = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
const STATE_KEY = 'sharecamera.kakaoState';

export const kakaoRedirectUri = () => `${window.location.origin}/auth/kakao`;

export function randomState(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

export function rememberState(store: Store, state: string, next: KakaoNext): void {
  store.setItem(STATE_KEY, JSON.stringify({ state, next }));
}

// Reads the query of the callback address. A matching state is used up.
export function readCallback(search: string, store: Store): KakaoCallback {
  const query = new URLSearchParams(search);
  const state = query.get('state');
  const raw = store.getItem(STATE_KEY);
  const saved = raw ? (JSON.parse(raw) as { state: string; next: KakaoNext }) : null;
  if (!saved || !state || state !== saved.state) return { type: 'invalid' };
  store.removeItem(STATE_KEY);
  const code = query.get('code');
  return code ? { type: 'ok', code, next: saved.next } : { type: 'cancelled', next: saved.next };
}

export function authorizeUrl(clientId: string, redirectUri: string, state: string): string {
  const query = new URLSearchParams({ client_id: clientId, redirect_uri: redirectUri, response_type: 'code', state });
  return `https://kauth.kakao.com/oauth/authorize?${query}`;
}

export function startKakaoLogin(next: KakaoNext): void {
  const state = randomState();
  if (config.kakaoClientId) {
    rememberState(window.sessionStorage, state, next);
    window.location.assign(authorizeUrl(config.kakaoClientId, kakaoRedirectUri(), state));
    return;
  }
  // Development build without a Kakao app: a server with the "local" profile accepts
  // "dev:{name}". Stripped from production exports.
  if (__DEV__) {
    const name = window.prompt('개발용 로그인: 사용자 이름을 아무거나 입력하세요', 'user1')?.trim();
    if (!name) return;
    rememberState(window.sessionStorage, state, next);
    window.location.assign(`/auth/kakao?${new URLSearchParams({ code: `dev:${name}`, state })}`);
    return;
  }
  Alert.alert('카카오 로그인을 쓸 수 없어요', '아직 준비 중이에요.');
}
