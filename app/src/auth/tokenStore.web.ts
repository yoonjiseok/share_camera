import type { TokenStore } from '../api/client';
import type { TokenPair } from '../api/types';

const KEY = 'sharecamera.tokens';

// Browser preview only: expo-secure-store has no web support. sessionStorage keeps a
// separate login per tab, which lets two tabs act as two different friends.
export const tokenStore: TokenStore = {
  async get() {
    const raw = window.sessionStorage.getItem(KEY);
    return raw ? (JSON.parse(raw) as TokenPair) : null;
  },
  async set(tokens) {
    const pair: TokenPair = { accessToken: tokens.accessToken, refreshToken: tokens.refreshToken };
    window.sessionStorage.setItem(KEY, JSON.stringify(pair));
  },
  async clear() {
    window.sessionStorage.removeItem(KEY);
  },
};
