export function isInviteCode(value: unknown): value is string {
  return typeof value === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(value);
}

// Pulls the invite code out of a pasted invite link (…/i/{code}) or a pasted code.
export function inviteCodeFromLink(value: string): string | null {
  const text = value.trim();
  const match = text.match(/\/i\/([A-Za-z0-9_-]{1,64})(?:[/?#]|$)/);
  if (match) return match[1];
  // A bare code: long enough that a stray word is not taken for one.
  return isInviteCode(text) && text.length >= 8 ? text : null;
}
