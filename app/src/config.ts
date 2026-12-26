import Constants from 'expo-constants';

type Extra = {
  apiBaseUrl?: string;
  supportContact?: string;
  privacyUrl?: string;
  termsUrl?: string;
  kakaoClientId?: string;
};

const extra = (Constants.expoConfig?.extra ?? {}) as Extra;

// A value still wrapped in <...> is an unfilled placeholder.
const real = (value: string | undefined) => (value && !/^<.*>$/.test(value) ? value : null);
// Only web addresses are opened; anything else counts as unset.
const link = (value: string | undefined) => (value && /^https?:\/\/\S+$/.test(value) ? value : null);

export const config = {
  apiBaseUrl: (extra.apiBaseUrl ?? 'http://localhost:8080').replace(/\/+$/, ''),
  // Operator contact shown in settings (store review needs a published contact).
  supportContact: real(extra.supportContact),
  // Legal documents hosted outside the app. Null: the app shows no link.
  privacyUrl: link(extra.privacyUrl),
  termsUrl: link(extra.termsUrl),
  // REST API key of the Kakao app; public (it is part of the authorize address).
  kakaoClientId: real(extra.kakaoClientId),
};
