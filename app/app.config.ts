/// <reference types="node" />
import type { ConfigContext, ExpoConfig } from 'expo/config';

// Build-time settings come from EXPO_PUBLIC_* environment variables (see README.md).
// Never put real keys in this file.
const apiBaseUrl = process.env.EXPO_PUBLIC_API_BASE_URL ?? 'http://localhost:8080';
const supportContact = process.env.EXPO_PUBLIC_SUPPORT_CONTACT ?? '<SUPPORT_CONTACT>';
// Links to the privacy policy and terms. The documents live outside the app; unset: no link is shown.
const privacyUrl = process.env.EXPO_PUBLIC_PRIVACY_URL;
const termsUrl = process.env.EXPO_PUBLIC_TERMS_URL;
const kakaoClientId = process.env.EXPO_PUBLIC_KAKAO_CLIENT_ID;

export default ({ config }: ConfigContext): ExpoConfig => ({
  ...config,
  name: 'sharecamera',
  slug: 'sharecamera',
  version: '1.0.0',
  // Needed by expo-router for in-app links; the site itself is opened over https.
  scheme: 'sharecamera',
  platforms: ['web'],
  icon: './assets/icon.png',
  web: {
    bundler: 'metro',
    // One page; the host must answer every path (/i/{code}, /rooms/…) with index.html.
    output: 'single',
    favicon: './assets/favicon.png',
  },
  // The HTML around the app (title, meta, lang) is public/index.html.
  plugins: ['expo-router', 'expo-font', 'expo-image'],
  extra: {
    apiBaseUrl,
    supportContact,
    privacyUrl,
    termsUrl,
    kakaoClientId,
  },
});
