import { deleteItem, getItem, setItem } from './kv';

// Invite code the user opened before finishing login / onboarding.
const KEY = 'sharecamera.pendingInvite';

const CODE_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;

export function isInviteCode(value: unknown): value is string {
  return typeof value === 'string' && CODE_PATTERN.test(value);
}

export async function savePendingInvite(code: string): Promise<void> {
  if (!isInviteCode(code)) return;
  await setItem(KEY, code);
}

// For an invite found in the background (install referrer): never replaces one the user opened.
export async function savePendingInviteIfNone(code: string): Promise<void> {
  if ((await getItem(KEY)) !== null) return;
  await savePendingInvite(code);
}

// Pulls the invite code out of a Play Store install referrer such as
// "invite_code=aB3x&utm_source=invite". Returns null when it carries none.
export function inviteCodeFromReferrer(referrer: unknown): string | null {
  if (typeof referrer !== 'string') return null;
  for (const text of [referrer, safeDecode(referrer)]) {
    for (const pair of text.split('&')) {
      const [key, value] = pair.split('=');
      if (key === 'invite_code' && isInviteCode(value)) return value;
    }
  }
  return null;
}

function safeDecode(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return '';
  }
}

// Returns the stored code and removes it, so the invite is continued only once.
export async function takePendingInvite(): Promise<string | null> {
  const code = await getItem(KEY);
  if (code === null) return null;
  await deleteItem(KEY);
  return isInviteCode(code) ? code : null;
}

export async function clearPendingInvite(): Promise<void> {
  await deleteItem(KEY);
}
