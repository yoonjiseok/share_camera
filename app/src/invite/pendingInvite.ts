import * as SecureStore from 'expo-secure-store';

// Invite code the user opened before finishing login / onboarding.
const KEY = 'sharecamera.pendingInvite';

const CODE_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;

export function isInviteCode(value: unknown): value is string {
  return typeof value === 'string' && CODE_PATTERN.test(value);
}

export async function savePendingInvite(code: string): Promise<void> {
  if (!isInviteCode(code)) return;
  await SecureStore.setItemAsync(KEY, code);
}

// Returns the stored code and removes it, so the invite is continued only once.
export async function takePendingInvite(): Promise<string | null> {
  const code = await SecureStore.getItemAsync(KEY);
  if (code === null) return null;
  await SecureStore.deleteItemAsync(KEY);
  return isInviteCode(code) ? code : null;
}

export async function clearPendingInvite(): Promise<void> {
  await SecureStore.deleteItemAsync(KEY);
}
