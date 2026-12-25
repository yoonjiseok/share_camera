import type { ConfigContext, ExpoConfig } from 'expo/config';

// Build-time settings come from EXPO_PUBLIC_* environment variables (see README.md).
// Never put real keys in this file.
const apiBaseUrl = process.env.EXPO_PUBLIC_API_BASE_URL ?? 'http://localhost:8080';
const inviteHost = process.env.EXPO_PUBLIC_INVITE_HOST;
const kakaoNativeAppKey = process.env.EXPO_PUBLIC_KAKAO_NATIVE_APP_KEY ?? '<KAKAO_NATIVE_APP_KEY>';

export default ({ config }: ConfigContext): ExpoConfig => ({
  ...config,
  name: 'sharecamera',
  slug: 'sharecamera',
  scheme: 'sharecamera',
  version: '1.0.0',
  orientation: 'portrait',
  icon: './assets/icon.png',
  userInterfaceStyle: 'light',
  ios: {
    bundleIdentifier: 'com.sharecamera.app',
    supportsTablet: false,
    usesAppleSignIn: true,
    // Universal links for https://<INVITE_HOST>/i/{code}. Skipped until the host is set.
    associatedDomains: inviteHost ? [`applinks:${inviteHost}`] : undefined,
  },
  android: {
    package: 'com.sharecamera.app',
    adaptiveIcon: {
      backgroundColor: '#FFF9F5',
      foregroundImage: './assets/android-icon-foreground.png',
      backgroundImage: './assets/android-icon-background.png',
      monochromeImage: './assets/android-icon-monochrome.png',
    },
    // Android app links for the same invite URL.
    intentFilters: inviteHost
      ? [
          {
            action: 'VIEW',
            autoVerify: true,
            data: [{ scheme: 'https', host: inviteHost, pathPrefix: '/i/' }],
            category: ['BROWSABLE', 'DEFAULT'],
          },
        ]
      : undefined,
  },
  plugins: [
    'expo-router',
    'expo-secure-store',
    'expo-apple-authentication',
    ['@react-native-seoul/kakao-login', { kakaoAppKey: kakaoNativeAppKey }],
    [
      'expo-build-properties',
      {
        android: {
          extraMavenRepos: ['https://devrepo.kakao.com/nexus/content/groups/public/'],
        },
      },
    ],
  ],
  extra: {
    apiBaseUrl,
  },
});
