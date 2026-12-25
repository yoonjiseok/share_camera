// Browser preview only: Kakao and Apple login need the native app. The token "dev:{name}"
// is accepted only by a server started with the "local" profile (LocalDevConfig).

export type ProviderCredentials = { token: string; authorizationCode?: string };

export async function getKakaoToken(): Promise<ProviderCredentials | null> {
  const name = window.prompt('개발용 로그인: 사용자 이름을 아무거나 입력하세요', 'user1')?.trim();
  return name ? { token: `dev:${name}` } : null;
}

export async function getAppleToken(): Promise<ProviderCredentials | null> {
  return null;
}

export async function signOutOfProviders(): Promise<void> {}
