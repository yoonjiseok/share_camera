// Browser preview only: Kakao and Apple login need the native app. The token "dev:{name}"
// is accepted only by a server started with the "local" profile (LocalDevConfig).

export async function getKakaoToken(): Promise<string | null> {
  const name = window.prompt('개발용 로그인: 사용자 이름을 아무거나 입력하세요', 'user1')?.trim();
  return name ? `dev:${name}` : null;
}

export async function getAppleToken(): Promise<string | null> {
  return null;
}

export async function signOutOfProviders(): Promise<void> {}
