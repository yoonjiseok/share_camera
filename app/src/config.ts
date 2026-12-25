import Constants from 'expo-constants';

const extra = (Constants.expoConfig?.extra ?? {}) as { apiBaseUrl?: string };

export const config = {
  apiBaseUrl: (extra.apiBaseUrl ?? 'http://localhost:8080').replace(/\/+$/, ''),
};
