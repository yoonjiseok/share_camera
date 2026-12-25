import { login as kakaoLogin, logout as kakaoLogout } from '@react-native-seoul/kakao-login';
import * as AppleAuthentication from 'expo-apple-authentication';

// Each function returns the provider token for POST /v1/auth/login,
// or null when the user cancelled. Tokens must never be logged.

export async function getKakaoToken(): Promise<string | null> {
  try {
    const token = await kakaoLogin();
    return token.accessToken;
  } catch (error) {
    if (isCancel(error)) return null;
    throw error;
  }
}

export async function getAppleToken(): Promise<string | null> {
  try {
    // No scopes: the app does not collect email or real name.
    const credential = await AppleAuthentication.signInAsync({ requestedScopes: [] });
    return credential.identityToken;
  } catch (error) {
    if (isCancel(error)) return null;
    throw error;
  }
}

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
