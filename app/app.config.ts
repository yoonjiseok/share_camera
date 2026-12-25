/// <reference types="node" />
import { existsSync } from 'node:fs';
import { join } from 'node:path';

import type { ConfigContext, ExpoConfig } from 'expo/config';

// Build-time settings come from EXPO_PUBLIC_* environment variables (see README.md).
// Never put real keys in this file.
const apiBaseUrl = process.env.EXPO_PUBLIC_API_BASE_URL ?? 'http://localhost:8080';
const inviteHost = process.env.EXPO_PUBLIC_INVITE_HOST;
const kakaoNativeAppKey = process.env.EXPO_PUBLIC_KAKAO_NATIVE_APP_KEY ?? '<KAKAO_NATIVE_APP_KEY>';
// RevenueCat public SDK keys (safe to ship in the app, but still supplied from outside the repo).
const revenueCatIosKey = process.env.EXPO_PUBLIC_REVENUECAT_IOS_KEY ?? '<REVENUECAT_IOS_KEY>';
const revenueCatAndroidKey = process.env.EXPO_PUBLIC_REVENUECAT_ANDROID_KEY ?? '<REVENUECAT_ANDROID_KEY>';
const supportContact = process.env.EXPO_PUBLIC_SUPPORT_CONTACT ?? '<SUPPORT_CONTACT>';
// Links to the privacy policy and terms. The documents live outside the app; unset: no link is shown.
const privacyUrl = process.env.EXPO_PUBLIC_PRIVACY_URL;
const termsUrl = process.env.EXPO_PUBLIC_TERMS_URL;

// Firebase (push notifications). The two config files come from the Firebase console and are
// not in the repo. Until both exist the Firebase plugins are left out, so `expo config` and
// prebuild keep working; the app then runs without push notifications.
const iosFirebaseFile = './GoogleService-Info.plist';
const androidFirebaseFile = './google-services.json';
const hasFirebase =
  existsSync(join(__dirname, iosFirebaseFile)) && existsSync(join(__dirname, androidFirebaseFile));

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
    googleServicesFile: hasFirebase ? iosFirebaseFile : undefined,
    infoPlist: {
      NSCameraUsageDescription: '모임 사진을 찍고 초대 QR을 읽는 데 카메라를 사용해요.',
      // Remote notifications wake the app to show new photos; uploads finish in the background.
      UIBackgroundModes: ['remote-notification'],
    },
    // Universal links for https://<INVITE_HOST>/i/{code}. Skipped until the host is set.
    associatedDomains: inviteHost ? [`applinks:${inviteHost}`] : undefined,
  },
  android: {
    package: 'com.sharecamera.app',
    googleServicesFile: hasFirebase ? androidFirebaseFile : undefined,
    permissions: ['android.permission.CAMERA', 'android.permission.POST_NOTIFICATIONS'],
    // Import uses the system photo picker only. Full photo access needs a Google Play review
    // and is not requested; photo location must never be readable (CLAUDE.md).
    blockedPermissions: [
      'android.permission.READ_MEDIA_IMAGES',
      'android.permission.READ_MEDIA_VIDEO',
      'android.permission.READ_MEDIA_AUDIO',
      'android.permission.READ_MEDIA_VISUAL_USER_SELECTED',
      'android.permission.READ_EXTERNAL_STORAGE',
      'android.permission.ACCESS_MEDIA_LOCATION',
      'android.permission.RECORD_AUDIO',
    ],
    adaptiveIcon: {
      backgroundColor: '#FFFFFF',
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
    'expo-font',
    'expo-image',
    'expo-background-task',
    [
      'expo-media-library',
      {
        photosPermission: '모임 시간에 찍은 사진을 찾아 방에 올리는 데 사진 보관함을 사용해요.',
        savePhotosPermission: '찍은 사진과 모임 사진을 사진 보관함에 저장해요.',
        isAccessMediaLocationEnabled: false,
        granularPermissions: [],
      },
    ],
    [
      'expo-image-picker',
      {
        photosPermission: '모임 시간에 찍은 사진을 찾아 방에 올리는 데 사진 보관함을 사용해요.',
        cameraPermission: '모임 사진을 찍고 초대 QR을 읽는 데 카메라를 사용해요.',
        microphonePermission: false,
      },
    ],
    ...(hasFirebase ? ['@react-native-firebase/app', '@react-native-firebase/messaging'] : []),
    [
      'expo-build-properties',
      {
        android: {
          extraMavenRepos: ['https://devrepo.kakao.com/nexus/content/groups/public/'],
        },
        // Firebase's iOS SDK needs static frameworks.
        ios: { useFrameworks: 'static' },
      },
    ],
  ],
  extra: {
    apiBaseUrl,
    revenueCatIosKey,
    revenueCatAndroidKey,
    supportContact,
    privacyUrl,
    termsUrl,
  },
});
