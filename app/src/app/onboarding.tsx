import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { cleanNickname, isNicknameTaken } from '../auth/nickname';
import { AgeCheck } from '../ui/AgeCheck';
import { Alert } from '../ui/alert';
import { Button, Screen } from '../ui/components';
import { ProfileFields } from '../ui/ProfileFields';
import { colors, GUTTER, spacing, type } from '../ui/theme';

// Only for a participant that a Kakao login just created: joining from a link asks for the
// profile on the join screen itself.
export default function OnboardingScreen() {
  const { state, updateProfile, signOut } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [ageConfirmed, setAgeConfirmed] = useState(false);
  const [saving, setSaving] = useState(false);
  const [nicknameError, setNicknameError] = useState<string | null>(null);

  const trimmed = cleanNickname(nickname);
  const canSubmit = Boolean(trimmed && profileColor && ageConfirmed);

  async function submit() {
    if (!canSubmit || !profileColor) return;
    setSaving(true);
    setNicknameError(null);
    try {
      await updateProfile({ nickname: trimmed, profileColor, ageConfirmed: true });
    } catch (error) {
      if (isNicknameTaken(error)) setNicknameError(errorMessage(error));
      else Alert.alert('저장하지 못했어요', errorMessage(error));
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
          onChangeNickname={(value) => {
            setNickname(value);
            setNicknameError(null);
          }}
          onChangeColor={setProfileColor}
          nicknameError={nicknameError}
        />
        <AgeCheck checked={ageConfirmed} onToggle={() => setAgeConfirmed((value) => !value)} />
        <View style={{ flex: 1 }} />
        <View style={{ gap: spacing.xs }}>
          <Button title="시작하기" onPress={submit} disabled={!canSubmit} loading={saving} />
          <Button
            title="다른 계정으로 로그인"
            variant="text"
            size="sm"
            onPress={() => void signOut().catch((error) => Alert.alert('로그아웃하지 못했어요', errorMessage(error)))}
          />
        </View>
      </ScrollView>
    </Screen>
  );
}
