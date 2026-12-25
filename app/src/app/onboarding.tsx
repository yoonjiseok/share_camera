import { useState } from 'react';
import { Pressable, ScrollView, Text, View } from 'react-native';

import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { Alert } from '../ui/alert';
import { Button, Screen } from '../ui/components';
import { Icon } from '../ui/Icon';
import { ProfileFields } from '../ui/ProfileFields';
import { colors, GUTTER, spacing, TOUCH, type } from '../ui/theme';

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
    <Screen>
      <ScrollView
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingVertical: spacing.xxl, gap: spacing.xxxl, flexGrow: 1 }}
        keyboardShouldPersistTaps="handled">
        <View style={{ gap: spacing.sm, marginTop: spacing.xxxl }}>
          <Text accessibilityRole="header" style={type.display}>
            프로필 만들기
          </Text>
          <Text style={[type.body, { color: colors.grey }]}>친구들에게 보일 이름과 색을 골라 주세요.</Text>
        </View>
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
          style={{ minHeight: TOUCH, flexDirection: 'row', alignItems: 'center', gap: spacing.md }}>
          <View
            style={{
              width: 20,
              height: 20,
              borderRadius: 10,
              borderWidth: 1,
              borderColor: ageConfirmed ? colors.ink : colors.lineStrong,
              backgroundColor: ageConfirmed ? colors.ink : colors.surface,
              alignItems: 'center',
              justifyContent: 'center',
            }}>
            {ageConfirmed && <Icon name="check" size={12} color={colors.surface} strokeWidth={2} />}
          </View>
          <Text style={type.body}>만 14세 이상이에요 (필수)</Text>
        </Pressable>
        <View style={{ flex: 1 }} />
        <View style={{ gap: spacing.xs }}>
          <Button title="시작하기" onPress={submit} disabled={!canSubmit} loading={saving} />
          <Button title="다른 계정으로 로그인" variant="text" size="sm" onPress={() => void signOut()} />
        </View>
      </ScrollView>
    </Screen>
  );
}
