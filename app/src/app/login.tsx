import * as AppleAuthentication from 'expo-apple-authentication';
import { useEffect, useState } from 'react';
import { Platform, Pressable, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { errorMessage } from '../api/errors';
import type { AuthProvider } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { getAppleToken, getKakaoToken } from '../auth/providers';
import { Alert } from '../ui/alert';
import { styles } from '../ui/components';
import { colors, radius, spacing } from '../ui/theme';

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
      const token = provider === 'kakao' ? await getKakaoToken() : await getAppleToken();
      // null means the user cancelled.
      if (token) await signIn(provider, token);
    } catch (error) {
      Alert.alert('로그인하지 못했어요', errorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  return (
    <SafeAreaView style={[styles.screen, { padding: spacing.lg }]}>
      <View style={{ flex: 1, justifyContent: 'center', gap: spacing.sm }}>
        <Text style={styles.title}>모임 사진,{'\n'}찍으면 바로 모여요</Text>
        <Text style={styles.message}>
          친구들과 방을 만들고 함께 찍어 보세요.
        </Text>
      </View>
      <View style={{ gap: spacing.sm, opacity: busy ? 0.6 : 1 }}>
        <Pressable
          accessibilityRole="button"
          disabled={busy}
          onPress={() => login('kakao')}
          style={[styles.button, { backgroundColor: colors.kakao }]}>
          <Text style={[styles.buttonText, { color: colors.kakaoText }]}>카카오로 시작하기</Text>
        </Pressable>
        {appleAvailable && (
          <AppleAuthentication.AppleAuthenticationButton
            buttonType={AppleAuthentication.AppleAuthenticationButtonType.CONTINUE}
            buttonStyle={AppleAuthentication.AppleAuthenticationButtonStyle.BLACK}
            cornerRadius={radius.md}
            onPress={() => login('apple')}
            style={{ height: 52 }}
          />
        )}
      </View>
    </SafeAreaView>
  );
}
