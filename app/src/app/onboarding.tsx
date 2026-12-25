import { useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';

import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { Alert } from '../ui/alert';
import { Button, styles } from '../ui/components';
import { ProfileFields } from '../ui/ProfileFields';
import { colors, spacing } from '../ui/theme';

export default function OnboardingScreen() {
  const { state, updateProfile, signOut } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [ageConfirmed, setAgeConfirmed] = useState(false);
  const [saving, setSaving] = useState(false);

  const trimmed = nickname.trim();
  const canSubmit = Boolean(trimmed && profileColor && ageConfirmed);

  async function submit() {
    if (!canSubmit || !profileColor) return;
    setSaving(true);
    try {
      await updateProfile({ nickname: trimmed, profileColor, ageConfirmed: true });
    } catch (error) {
      Alert.alert('저장하지 못했어요', errorMessage(error));
      setSaving(false);
    }
  }

  return (
    <ScrollView
      style={styles.screen}
      contentContainerStyle={[styles.content, { padding: spacing.lg, gap: spacing.lg }]}
      keyboardShouldPersistTaps="handled">
      <Text style={styles.message}>친구들에게 보일 이름과 색을 골라 주세요.</Text>
      <ProfileFields
        nickname={nickname}
        profileColor={profileColor}
        onChangeNickname={setNickname}
        onChangeColor={setProfileColor}
      />
      <Pressable
        accessibilityRole="checkbox"
        accessibilityState={{ checked: ageConfirmed }}
        onPress={() => setAgeConfirmed((value) => !value)}
        style={styles.row}>
        <View
          style={{
            width: 24,
            height: 24,
            borderRadius: 6,
            borderWidth: 2,
            borderColor: ageConfirmed ? colors.primary : colors.border,
            backgroundColor: ageConfirmed ? colors.primary : colors.surface,
            alignItems: 'center',
            justifyContent: 'center',
          }}>
          {ageConfirmed && <Text style={{ color: colors.surface, fontWeight: '700' }}>✓</Text>}
        </View>
        <Text style={styles.body}>만 14세 이상이에요 (필수)</Text>
      </Pressable>
      <Button title="시작하기" onPress={submit} disabled={!canSubmit} loading={saving} />
      <Button title="다른 계정으로 로그인" variant="secondary" onPress={() => void signOut()} />
    </ScrollView>
  );
}
