import Constants from 'expo-constants';
import { Platform } from 'react-native';

type Extra = {
  apiBaseUrl?: string;
  revenueCatIosKey?: string;
  revenueCatAndroidKey?: string;
  supportContact?: string;
};

const extra = (Constants.expoConfig?.extra ?? {}) as Extra;

// A value still wrapped in <...> is an unfilled placeholder.
const real = (value: string | undefined) => (value && !/^<.*>$/.test(value) ? value : null);

export const config = {
  apiBaseUrl: (extra.apiBaseUrl ?? 'http://localhost:8080').replace(/\/+$/, ''),
  // RevenueCat public SDK key for this platform; null until it is supplied.
  revenueCatKey: real(Platform.OS === 'ios' ? extra.revenueCatIosKey : extra.revenueCatAndroidKey),
  // Operator contact shown in settings (store review needs a published contact).
  supportContact: real(extra.supportContact),
};
