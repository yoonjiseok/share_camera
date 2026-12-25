import { login as kakaoLogin, logout as kakaoLogout } from '@react-native-seoul/kakao-login';
import * as AppleAuthentication from 'expo-apple-authentication';

// Each function returns what POST /v1/auth/login needs from the provider,
// or null when the user cancelled. None of it may ever be logged.
export type ProviderCredentials = { token: string; authorizationCode?: string };

export async function getKakaoToken(): Promise<ProviderCredentials | null> {
  try {
    const token = await kakaoLogin();
    return { token: token.accessToken };
  } catch (error) {
    if (isCancel(error)) return null;
    throw error;
  }
}

export async function getAppleToken(): Promise<ProviderCredentials | null> {
  try {
    // No scopes: the app does not collect email or real name.
    const credential = await AppleAuthentication.signInAsync({ requestedScopes: [] });
    if (!credential.identityToken) return null;
    // The one-time authorization code lets the server revoke the Apple token when the
    // account is deleted (Apple requires this of apps that offer Sign in with Apple).
    return { token: credential.identityToken, authorizationCode: credential.authorizationCode ?? undefined };
  } catch (error) {
    if (isCancel(error)) return null;
    throw error;
  }
}

// Clears this device's Kakao session (logout and account deletion). Unlinking the Kakao
// account itself is done by the server when the account is deleted.
export async function signOutOfProviders(): Promise<void> {
  try {
    await kakaoLogout();
  } catch {
    // Not logged in with Kakao, or already logged out.
  }
}

function isCancel(error: unknown): boolean {
  const { code, message } = (error ?? {}) as { code?: string; message?: string };
  return code === 'ERR_REQUEST_CANCELED' || /cancel/i.test(`${code ?? ''} ${message ?? ''}`);
}
