import { invitedCode, type KakaoNext } from '../auth/kakao';

// Carries a Kakao login that started on an invite screen back to that screen. Memory only:
// the callback screen and the invite screen are in the same page load.
export type KakaoReturn = {
  code: string;
  // Why the login did not happen; null when it did, and the invite is to be accepted.
  failure: string | null;
};

export const KAKAO_CANCELLED = '카카오 로그인을 마치지 못했어요. 다시 시도해 주세요.';

let pending: KakaoReturn | null = null;

// The invite screen to go back to, or null when the login did not start on an invite.
export function returnToInvite(next: KakaoNext, failure: string | null): `/i/${string}` | null {
  const code = invitedCode(next);
  if (!code) return null;
  pending = { code, failure };
  return `/i/${code}`;
}

export const peekKakaoReturn = (code: string) => (pending?.code === code ? pending : null);

// Whether the returning screen accepts the invite by itself. Joining needs the age
// confirmation, so an unfinished profile (a participant Kakao login just made) gets the form
// first and is accepted after it.
export const acceptsOnReturn = (returned: KakaoReturn | null, profileComplete: boolean) =>
  returned !== null && returned.failure === null && profileComplete;

export const clearKakaoReturn = () => {
  pending = null;
};
