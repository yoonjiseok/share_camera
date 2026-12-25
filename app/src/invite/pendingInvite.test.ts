import {
  clearPendingInvite,
  inviteCodeFromReferrer,
  isInviteCode,
  savePendingInvite,
  savePendingInviteIfNone,
  takePendingInvite,
} from './pendingInvite';

jest.mock('expo-secure-store', () => {
  const items = new Map<string, string>();
  return {
    getItemAsync: async (key: string) => items.get(key) ?? null,
    setItemAsync: async (key: string, value: string) => {
      items.set(key, value);
    },
    deleteItemAsync: async (key: string) => {
      items.delete(key);
    },
  };
});

describe('pending invite', () => {
  beforeEach(() => clearPendingInvite());

  it('returns null when nothing was saved', async () => {
    await expect(takePendingInvite()).resolves.toBeNull();
  });

  it('hands the saved code back once, after login finishes', async () => {
    await savePendingInvite('aB3_x-9');

    await expect(takePendingInvite()).resolves.toBe('aB3_x-9');
    await expect(takePendingInvite()).resolves.toBeNull();
  });

  it('keeps only the most recently opened invite', async () => {
    await savePendingInvite('first');
    await savePendingInvite('second');

    await expect(takePendingInvite()).resolves.toBe('second');
  });

  it('ignores values that are not invite codes', async () => {
    await savePendingInvite('../rooms/1');

    await expect(takePendingInvite()).resolves.toBeNull();
    expect(isInviteCode('abc/def')).toBe(false);
    expect(isInviteCode('')).toBe(false);
    expect(isInviteCode(undefined)).toBe(false);
  });

  it('is dropped on logout', async () => {
    await savePendingInvite('abc123');
    await clearPendingInvite();

    await expect(takePendingInvite()).resolves.toBeNull();
  });

  it('an invite from the install referrer does not replace one the user opened', async () => {
    await savePendingInvite('opened');
    await savePendingInviteIfNone('referrer');
    await expect(takePendingInvite()).resolves.toBe('opened');

    await savePendingInviteIfNone('referrer');
    await expect(takePendingInvite()).resolves.toBe('referrer');
  });
});

describe('install referrer', () => {
  it('finds the invite code the landing page put in the Play Store link', () => {
    expect(inviteCodeFromReferrer('invite_code=aB3_x-9')).toBe('aB3_x-9');
    expect(inviteCodeFromReferrer('utm_source=invite&invite_code=aB3_x-9&utm_medium=link')).toBe('aB3_x-9');
    // Still encoded once.
    expect(inviteCodeFromReferrer('invite_code%3DaB3_x-9')).toBe('aB3_x-9');
  });

  it('ignores a referrer without a usable code', () => {
    expect(inviteCodeFromReferrer('utm_source=google-play&utm_medium=organic')).toBeNull();
    expect(inviteCodeFromReferrer('invite_code=')).toBeNull();
    expect(inviteCodeFromReferrer('invite_code=../../settings')).toBeNull();
    expect(inviteCodeFromReferrer('my_invite_code=abc')).toBeNull();
    expect(inviteCodeFromReferrer('%E0%A4%A')).toBeNull();
    expect(inviteCodeFromReferrer(undefined)).toBeNull();
  });
});
