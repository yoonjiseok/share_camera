import * as SecureStore from 'expo-secure-store';

import type { TokenStore } from '../api/client';
import type { TokenPair } from '../api/types';

const KEY = 'sharecamera.tokens';

let cached: TokenPair | null | undefined;

// Server tokens live in the device keychain / keystore only. Never log them.
export const tokenStore: TokenStore = {
  async get() {
    if (cached === undefined) {
      const raw = await SecureStore.getItemAsync(KEY);
      cached = raw ? (JSON.parse(raw) as TokenPair) : null;
    }
    return cached;
  },
  async set(tokens) {
    cached = { accessToken: tokens.accessToken, refreshToken: tokens.refreshToken };
    await SecureStore.setItemAsync(KEY, JSON.stringify(cached));
  },
  async clear() {
    cached = null;
    await SecureStore.deleteItemAsync(KEY);
  },
};
