import * as AppleAuthentication from 'expo-apple-authentication';
import { useEffect, useState } from 'react';
import { ActivityIndicator, Linking, Platform, Pressable, Text, View } from 'react-native';

import { errorMessage } from '../api/errors';
import type { AuthProvider } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { getAppleToken, getKakaoToken } from '../auth/providers';
import { config } from '../config';
import { Alert } from '../ui/alert';
import { Screen } from '../ui/components';
import { colors, font, GUTTER, radius, spacing, type } from '../ui/theme';

// Shown only when the addresses are configured; the documents themselves are not part of the app.
const legalLinks = [
  { title: '개인정보 처리방침', url: config.privacyUrl },
  { title: '이용약관', url: config.termsUrl },
].filter((item): item is { title: string; url: string } => item.url !== null);

export default function LoginScreen() {
  const { signIn } = useAuth();
  const [busy, setBusy] = useState(false);
  const [appleAvailable, setAppleAvailable] = useState(false);

  useEffect(() => {
    if (Platform.OS !== 'ios') return;
    void AppleAuthentication.isAvailableAsync().then(setAppleAvailable);
  }, []);

  async function login(provider: AuthProvider) {
    if (busy) return;
    setBusy(true);
    try {
      const credentials = provider === 'kakao' ? await getKakaoToken() : await getAppleToken();
      // null means the user cancelled.
      if (credentials) await signIn(provider, credentials);
    } catch (error) {
      Alert.alert('로그인하지 못했어요', errorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Screen style={{ paddingHorizontal: GUTTER, paddingBottom: spacing.xxl }}>
      <View style={{ flex: 1, paddingTop: 96, gap: spacing.lg }}>
        <Text accessibilityRole="header" style={[type.display, { fontSize: 32, lineHeight: 46, letterSpacing: -1 }]}>
          모임 사진,{'\n'}찍으면 바로 모여요
        </Text>
        <Text style={[type.body, { color: colors.grey, lineHeight: 25 }]}>
          친구들과 방을 만들고 함께 찍으면{'\n'}원본 그대로 한곳에 모여요.
        </Text>
      </View>
      <View style={{ gap: spacing.sm }}>
        <Pressable
          accessibilityRole="button"
          accessibilityState={{ busy }}
          disabled={busy}
          onPress={() => login('kakao')}
          style={({ pressed }) => ({
            minHeight: 52,
            borderRadius: radius.control,
            backgroundColor: colors.kakao,
            alignItems: 'center',
            justifyContent: 'center',
            opacity: pressed || busy ? 0.7 : 1,
          })}>
          {busy ? (
            <ActivityIndicator size="small" color={colors.kakaoText} />
          ) : (
            <Text style={{ fontFamily: font.medium, fontSize: 15, letterSpacing: -0.2, color: colors.kakaoText }}>
              카카오로 시작하기
            </Text>
          )}
        </Pressable>
        {appleAvailable && (
          <AppleAuthentication.AppleAuthenticationButton
            buttonType={AppleAuthentication.AppleAuthenticationButtonType.CONTINUE}
            buttonStyle={AppleAuthentication.AppleAuthenticationButtonStyle.BLACK}
            cornerRadius={radius.control}
            onPress={() => login('apple')}
            style={{ height: 52 }}
          />
        )}
        <Text style={[type.small, { textAlign: 'center', marginTop: spacing.md }]}>
          닉네임과 프로필 색만 받아요. 연락처는 보지 않아요.
        </Text>
        {legalLinks.length > 0 && (
          <View style={{ flexDirection: 'row', justifyContent: 'center', gap: spacing.lg }}>
            {legalLinks.map((item) => (
              <Pressable
                key={item.title}
                accessibilityRole="link"
                hitSlop={12}
                onPress={() => void Linking.openURL(item.url)}
                style={({ pressed }) => ({ opacity: pressed ? 0.5 : 1 })}>
                <Text style={[type.small, { textDecorationLine: 'underline' }]}>{item.title}</Text>
              </Pressable>
            ))}
          </View>
        )}
      </View>
    </Screen>
  );
}
