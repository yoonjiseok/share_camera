import { useState } from 'react';
import { ScrollView, View } from 'react-native';

import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { Alert } from '../ui/alert';
import { Button, Card, SectionTitle, styles } from '../ui/components';
import { ProfileFields } from '../ui/ProfileFields';
import { spacing } from '../ui/theme';

export default function SettingsScreen() {
  const { state, updateProfile, signOut, deleteAccount } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [saving, setSaving] = useState(false);
  const [leaving, setLeaving] = useState(false);

  const trimmed = nickname.trim();
  const changed = trimmed !== (user?.nickname ?? '') || profileColor !== (user?.profileColor ?? null);

  async function save() {
    if (!trimmed || !profileColor) return;
    setSaving(true);
    try {
      await updateProfile({ nickname: trimmed, profileColor });
    } catch (error) {
      Alert.alert('저장하지 못했어요', errorMessage(error));
    } finally {
      setSaving(false);
    }
  }

  function confirmLogout() {
    Alert.alert('로그아웃할까요?', undefined, [
      { text: '취소', style: 'cancel' },
      { text: '로그아웃', onPress: () => void signOut() },
    ]);
  }

  function confirmDelete() {
    Alert.alert(
      '정말 탈퇴할까요?',
      '내가 올린 사진이 모든 방에서 사라지고 되돌릴 수 없어요.',
      [
        { text: '취소', style: 'cancel' },
        {
          text: '탈퇴하기',
          style: 'destructive',
          onPress: async () => {
            setLeaving(true);
            try {
              await deleteAccount();
            } catch (error) {
              setLeaving(false);
              Alert.alert('탈퇴하지 못했어요', errorMessage(error));
            }
          },
        },
      ],
    );
  }

  return (
    <ScrollView style={styles.screen} contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
      <SectionTitle>프로필</SectionTitle>
      <Card style={{ gap: spacing.md }}>
        <ProfileFields
          nickname={nickname}
          profileColor={profileColor}
          onChangeNickname={setNickname}
          onChangeColor={setProfileColor}
        />
        <Button title="저장" onPress={save} disabled={!changed || !trimmed || !profileColor} loading={saving} />
      </Card>
      <View style={{ gap: spacing.sm, marginTop: spacing.lg }}>
        <Button title="로그아웃" variant="secondary" onPress={confirmLogout} />
        <Button title="탈퇴하기" variant="danger" onPress={confirmDelete} loading={leaving} />
      </View>
    </ScrollView>
  );
}
