import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Linking, ScrollView, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { config } from '../config';
import { updateAppSettings, useAppSettings } from '../settings/appSettings';
import { Alert } from '../ui/alert';
import {
  Avatar,
  Button,
  Chevron,
  Divider,
  Header,
  Row,
  Screen,
  Section,
  SectionTitle,
  SwitchRow,
} from '../ui/components';
import { formatDate } from '../ui/format';
import { ProfileFields } from '../ui/ProfileFields';
import { GUTTER, spacing, type } from '../ui/theme';
import { uploadQueue, useUploadQueue } from '../upload';

export default function SettingsScreen() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const { state, updateProfile, signOut, deleteAccount } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  const settings = useAppSettings();
  const waiting = useUploadQueue().items.length;
  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [saving, setSaving] = useState(false);
  const [leaving, setLeaving] = useState(false);

  const blocks = useQuery({ queryKey: ['blocks'], queryFn: api.listBlocks });
  const subscription = useQuery({ queryKey: ['mySubscription'], queryFn: api.getMySubscription });
  const unblock = useMutation({
    mutationFn: (userId: string) => api.setBlocked(userId, false),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['blocks'] });
      void queryClient.invalidateQueries({ queryKey: ['photos'] });
    },
    onError: (error) => Alert.alert('차단을 풀지 못했어요', errorMessage(error)),
  });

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
    Alert.alert(
      '로그아웃할까요?',
      waiting > 0 ? `아직 올리지 못한 사진 ${waiting}장은 올라가지 않아요.` : undefined,
      [
        { text: '취소', style: 'cancel' },
        { text: '로그아웃', onPress: () => void signOut() },
      ],
    );
  }

  function confirmDelete() {
    Alert.alert('정말 탈퇴할까요?', '내가 올린 사진이 모든 방에서 사라지고 되돌릴 수 없어요.', [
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
    ]);
  }

  const blocked = blocks.data?.users ?? [];
  const legalLinks = [
    { title: '개인정보 처리방침', url: config.privacyUrl },
    { title: '이용약관', url: config.termsUrl },
  ].filter((item): item is { title: string; url: string } => item.url !== null);
  const mine = subscription.data;
  const subscriptionLabel = !mine
    ? ''
    : mine.status === 'active'
      ? `구독 중${mine.currentPeriodEnd ? ` · ${formatDate(mine.currentPeriodEnd)}까지` : ''}`
      : mine.status === 'expired'
        ? '구독이 끝났어요'
        : '무료';

  return (
    <Screen>
      <Header title="설정" onBack={() => router.back()} />
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.huge }} keyboardShouldPersistTaps="handled">
        <Section style={{ gap: spacing.xxl, paddingTop: spacing.lg }}>
          <ProfileFields
            nickname={nickname}
            profileColor={profileColor}
            onChangeNickname={setNickname}
            onChangeColor={setProfileColor}
          />
          <Button
            title="프로필 저장"
            variant="outline"
            size="md"
            onPress={save}
            disabled={!changed || !trimmed || !profileColor}
            loading={saving}
          />
        </Section>

        <SectionTitle>구독</SectionTitle>
        <Section>
          {/* Status here; the subscription screen has subscribe, restore and how to cancel. */}
          <Row last label="내 구독" onPress={() => router.push('/paywall')}>
            <View style={{ flex: 1, paddingVertical: spacing.md }}>
              <Text style={type.body}>내 구독</Text>
              <Text style={type.caption}>
                {mine?.status === 'active'
                  ? '내가 들어가 있는 모든 방이 장수 제한 없이 보관돼요'
                  : '구독, 구매 복원, 해지 방법을 볼 수 있어요'}
              </Text>
            </View>
            <Text style={type.caption}>{subscriptionLabel}</Text>
            <Chevron />
          </Row>
        </Section>

        <SectionTitle>사진</SectionTitle>
        <Section>
          <SwitchRow
            title="셀룰러 데이터로 올리기"
            description={settings.allowCellular ? '어디서든 바로 올려요' : 'Wi-Fi에 연결됐을 때만 올려요'}
            value={settings.allowCellular}
            onChange={(allowCellular) => {
              void updateAppSettings({ allowCellular }).then(() => uploadQueue.drain());
            }}
          />
          <SwitchRow
            last
            title="찍은 사진을 사진첩에도 저장"
            description="앱 카메라로 찍은 사진을 휴대폰에도 남겨요"
            value={settings.saveToLibrary}
            onChange={(saveToLibrary) => void updateAppSettings({ saveToLibrary })}
          />
        </Section>

        <SectionTitle>차단한 친구</SectionTitle>
        <Section>
          {blocks.isPending ? (
            <Row last>
              <Text style={type.caption}>불러오는 중이에요…</Text>
            </Row>
          ) : blocks.isError ? (
            <Row last>
              <Text style={[type.caption, { flex: 1 }]}>{errorMessage(blocks.error)}</Text>
              <Button title="다시 시도" variant="text" size="sm" onPress={() => void blocks.refetch()} />
            </Row>
          ) : blocked.length === 0 ? (
            <Row last>
              <Text style={type.caption}>차단한 친구가 없어요.</Text>
            </Row>
          ) : (
            blocked.map((person, index) => (
              <Row key={person.userId} last={index === blocked.length - 1}>
                <Avatar nickname={person.nickname} color={person.profileColor} size={28} />
                <Text numberOfLines={1} style={[type.body, { flex: 1 }]}>
                  {person.nickname ?? '이름 없는 친구'}
                </Text>
                <Button
                  title="차단 풀기"
                  variant="outline"
                  size="sm"
                  disabled={unblock.isPending}
                  onPress={() => unblock.mutate(person.userId)}
                />
              </Row>
            ))
          )}
        </Section>

        <SectionTitle>문의와 신고</SectionTitle>
        <Section style={{ gap: spacing.xs, paddingTop: spacing.sm }}>
          <Text style={[type.body, { fontSize: 14, lineHeight: 22 }]}>
            문제가 되는 사진은 사진을 크게 연 뒤 더 보기에서 신고하거나 올린 친구를 차단할 수 있어요.
          </Text>
          <Text style={type.caption}>
            {config.supportContact ? `운영자 연락처: ${config.supportContact}` : '운영자 연락처는 출시 전에 이곳에 표시돼요.'}
          </Text>
        </Section>

        {legalLinks.length > 0 && (
          <Section style={{ marginTop: spacing.xl }}>
            {legalLinks.map((item, index) => (
              <Row
                key={item.title}
                last={index === legalLinks.length - 1}
                label={item.title}
                onPress={() => void Linking.openURL(item.url)}>
                <Text style={[type.body, { flex: 1 }]}>{item.title}</Text>
                <Chevron />
              </Row>
            ))}
          </Section>
        )}

        <View style={{ marginTop: spacing.xxxl }}>
          <Divider />
          <View style={{ alignItems: 'flex-start', paddingHorizontal: GUTTER - spacing.md, paddingTop: spacing.sm }}>
            <Button title="로그아웃" variant="text" size="md" onPress={confirmLogout} />
            <Button title="탈퇴하기" variant="danger" size="md" onPress={confirmDelete} loading={leaving} />
          </View>
        </View>
      </ScrollView>
    </Screen>
  );
}
