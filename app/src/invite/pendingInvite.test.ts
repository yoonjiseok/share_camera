import { clearPendingInvite, isInviteCode, savePendingInvite, takePendingInvite } from './pendingInvite';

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
});
