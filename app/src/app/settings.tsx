import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useEffect, useState } from 'react';
import { Linking, ScrollView, Text, View } from 'react-native';

import { api } from '../api';
import { ApiError, errorMessage, serverMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { startKakaoLogin } from '../auth/kakao';
import { cleanNickname, isNicknameTaken } from '../auth/nickname';
import { canSignOutOthers, otherSessionsCaption } from '../auth/otherSessions';
import { config } from '../config';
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
  Sheet,
  SheetItem,
} from '../ui/components';
import { legalLinks } from '../ui/LegalLinks';
import { momentOf } from '../plan/dates';
import { useCancelSubscription } from '../plan/useCancelSubscription';
import { ProfileFields } from '../ui/ProfileFields';
import { GUTTER, spacing, type } from '../ui/theme';
import { useBack } from '../ui/useBack';
import { useUploadQueue } from '../upload';
import { saveToPhone, takenHere } from '../upload/rescue';

export default function SettingsScreen() {
  const router = useRouter();
  const back = useBack('/');
  const queryClient = useQueryClient();
  const { state, updateProfile, signOut, deleteAccount } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  const queued = useUploadQueue().items;
  const waiting = queued.length;
  // Logging out or withdrawing drops what is waiting; a photo just taken may be only there.
  const camera = takenHere(queued);
  const keepFirst =
    camera.length > 0 ? [{ text: '휴대폰에 저장', onPress: () => void saveToPhone(camera) }] : [];
  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [saving, setSaving] = useState(false);
  const [nicknameError, setNicknameError] = useState<string | null>(null);
  const [leaving, setLeaving] = useState(false);
  const [offeringKakao, setOfferingKakao] = useState(false);

  const blocks = useQuery({ queryKey: ['blocks'], queryFn: api.listBlocks });
  // Rooms the caller pays for, and which of them they are still in.
  const paid = useQuery({ queryKey: ['mySubscriptions'], queryFn: api.listMySubscriptions });
  const rooms = useQuery({ queryKey: ['rooms'], queryFn: api.listRooms });
  const { confirmCancel, cancelling } = useCancelSubscription();
  // The server's sentence when withdrawing is refused because a room is being paid for.
  const [stillPaying, setStillPaying] = useState<string | null>(null);
  const unblock = useMutation({
    mutationFn: (userId: string) => api.setBlocked(userId, false),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['blocks'] });
      void queryClient.invalidateQueries({ queryKey: ['photos'] });
    },
    onError: (error) => Alert.alert('차단을 풀지 못했어요', errorMessage(error)),
  });

  const others = useQuery({ queryKey: ['otherSessions'], queryFn: api.otherSessions });
  const otherCount = others.data ?? null;
  const [othersSignedOut, setOthersSignedOut] = useState(false);
  const signOutOthers = useMutation({
    mutationFn: api.logoutOtherDevices,
    onSuccess: () => {
      setOthersSignedOut(true);
      return queryClient.invalidateQueries({ queryKey: ['otherSessions'] });
    },
    onError: (error) => Alert.alert('로그아웃하지 못했어요', errorMessage(error)),
  });
  // The confirmation line gives way to the count again after a moment.
  useEffect(() => {
    if (!othersSignedOut) return;
    const timer = setTimeout(() => setOthersSignedOut(false), 3000);
    return () => clearTimeout(timer);
  }, [othersSignedOut]);
  const otherCaption = othersSignedOut ? '다른 기기에서 로그아웃했어요' : otherSessionsCaption(otherCount);

  function confirmSignOutOthers() {
    Alert.alert(
      '다른 기기에서 모두 로그아웃할까요?',
      '이 기기는 그대로 로그인되어 있어요. 다른 기기에서 올리던 사진은 멈춰요.',
      [
        { text: '취소', style: 'cancel' },
        { text: '모두 로그아웃', onPress: () => signOutOthers.mutate() },
      ],
    );
  }

  const trimmed = cleanNickname(nickname);
  const renamed = trimmed !== cleanNickname(user?.nickname ?? '');
  const changed = renamed || profileColor !== (user?.profileColor ?? null);

  async function save() {
    if (!trimmed || !profileColor) return;
    setSaving(true);
    setNicknameError(null);
    try {
      await updateProfile(renamed ? { nickname: trimmed, profileColor } : { profileColor });
    } catch (error) {
      if (isNicknameTaken(error)) setNicknameError(errorMessage(error));
      else Alert.alert('저장하지 못했어요', errorMessage(error));
    } finally {
      setSaving(false);
    }
  }

  const unsent = waiting > 0 ? `아직 올리지 못한 사진 ${waiting}장은 올라가지 않아요.` : null;

  function logout() {
    void signOut().catch((error) => Alert.alert('로그아웃하지 못했어요', errorMessage(error)));
  }

  function confirmLogout() {
    // Without Kakao there is no way back to this participant: offer to connect it first.
    if (user && !user.kakaoLinked) return setOfferingKakao(true);
    Alert.alert('로그아웃할까요?', unsent ?? undefined, [
      { text: '취소', style: 'cancel' },
      ...keepFirst,
      { text: '로그아웃', onPress: logout },
    ]);
  }

  function confirmDelete() {
    Alert.alert('정말 탈퇴할까요?', ['내가 올린 사진이 모든 방에서 사라지고 되돌릴 수 없어요.', unsent].filter(Boolean).join('\n'), [
      { text: '취소', style: 'cancel' },
      ...keepFirst,
      {
        text: '탈퇴하기',
        style: 'destructive',
        onPress: async () => {
          setLeaving(true);
          try {
            await deleteAccount();
          } catch (error) {
            setLeaving(false);
            if (error instanceof ApiError && error.code === 'SUBSCRIPTION_ACTIVE') {
              void paid.refetch();
              return setStillPaying(serverMessage(error));
            }
            Alert.alert('탈퇴하지 못했어요', errorMessage(error));
          }
        },
      },
    ]);
  }

  const blocked = blocks.data?.users ?? [];
  const subscriptions = paid.data?.subscriptions ?? [];
  const isMember = (roomId: string) => rooms.data?.rooms.some((room) => room.id === roomId) ?? false;

  return (
    <Screen>
      <Header title="설정" onBack={back} />
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.huge }} keyboardShouldPersistTaps="handled">
        <Section style={{ gap: spacing.xxl, paddingTop: spacing.lg }}>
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
          <Button
            title="프로필 저장"
            variant="outline"
            size="md"
            onPress={save}
            disabled={!changed || !trimmed || !profileColor}
            loading={saving}
          />
        </Section>

        <SectionTitle>카카오 연결</SectionTitle>
        <Section>
          {user?.kakaoLinked ? (
            <Row last>
              <Text style={[type.body, { flex: 1 }]}>카카오 계정</Text>
              <Text style={type.caption}>연결됨</Text>
            </Row>
          ) : (
            <View style={{ gap: spacing.sm, paddingVertical: spacing.sm }}>
              <Button title="카카오 연결" variant="outline" size="md" onPress={() => startKakaoLogin('settings')} />
              <Text style={type.caption}>카카오를 연결하면 다른 기기에서도 내 방과 사진을 찾을 수 있어요</Text>
            </View>
          )}
        </Section>

        {subscriptions.length > 0 && (
          <>
            <SectionTitle>결제 중인 방</SectionTitle>
            <Section>
              {subscriptions.map((item, index) => (
                <Row key={item.roomId} last={index === subscriptions.length - 1}>
                  <View style={{ flex: 1, minWidth: 0, paddingVertical: spacing.md }}>
                    <Text numberOfLines={1} style={type.body}>
                      {item.roomName}
                    </Text>
                    <Text style={type.caption}>
                      {item.cancelRequestedAt ? '해지함 · ' : '구독 · '}
                      {momentOf(item.currentPeriodEnd)}까지
                    </Text>
                  </View>
                  {isMember(item.roomId) && (
                    <Button
                      title="방 보기"
                      label={`${item.roomName} 방 보기`}
                      variant="outline"
                      size="sm"
                      onPress={() => router.push(`/rooms/${item.roomId}`)}
                    />
                  )}
                  {!item.cancelRequestedAt && (
                    <Button
                      title="해지"
                      label={`${item.roomName} 구독 해지`}
                      variant="text"
                      size="sm"
                      disabled={cancelling}
                      onPress={() => confirmCancel(item.roomId, item.currentPeriodEnd)}
                    />
                  )}
                </Row>
              ))}
            </Section>
          </>
        )}

        {user?.kakaoLinked && (
          <Section style={{ marginTop: spacing.xl }}>
            <Row last label="결제 내역" onPress={() => router.push('/payments')}>
              <Text style={[type.body, { flex: 1 }]}>결제 내역</Text>
              <Chevron />
            </Row>
          </Section>
        )}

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

        <Section style={{ marginTop: spacing.xl }}>
          <Row last>
            <View style={{ flex: 1, minWidth: 0, paddingVertical: spacing.md }}>
              <Text style={type.body}>다른 기기에서 로그아웃</Text>
              <Text style={type.caption}>휴대폰을 잃어버렸거나 다른 컴퓨터에서 로그아웃을 잊었을 때 써요</Text>
              {otherCaption && (
                <Text accessibilityLiveRegion="polite" style={type.caption}>
                  {otherCaption}
                </Text>
              )}
            </View>
            <Button
              title="로그아웃"
              label="다른 기기에서 로그아웃"
              variant="outline"
              size="sm"
              disabled={!canSignOutOthers(otherCount)}
              loading={signOutOthers.isPending}
              onPress={confirmSignOutOthers}
            />
          </Row>
        </Section>

        <View style={{ marginTop: spacing.xxxl }}>
          <Divider />
          <View style={{ alignItems: 'flex-start', paddingHorizontal: GUTTER - spacing.md, paddingTop: spacing.sm }}>
            <Button title="로그아웃" variant="text" size="md" onPress={confirmLogout} />
            <Button title="탈퇴하기" variant="danger" size="md" onPress={confirmDelete} loading={leaving} />
          </View>
        </View>
      </ScrollView>

      <Sheet visible={stillPaying !== null} title="아직 탈퇴할 수 없어요" onClose={() => setStillPaying(null)}>
        <Text style={[type.caption, { marginBottom: spacing.sm }]}>{stillPaying}</Text>
        {subscriptions
          .filter((item) => !item.cancelRequestedAt)
          .map((item) => (
            <SheetItem
              key={item.roomId}
              title={isMember(item.roomId) ? `${item.roomName} 방으로 가기` : `${item.roomName} 구독 해지`}
              onPress={() => {
                setStillPaying(null);
                if (isMember(item.roomId)) router.push(`/rooms/${item.roomId}`);
                else confirmCancel(item.roomId, item.currentPeriodEnd);
              }}
            />
          ))}
      </Sheet>
      <Sheet visible={offeringKakao} title="로그아웃하면 돌아올 수 없어요" onClose={() => setOfferingKakao(false)}>
        <Text style={[type.caption, { marginBottom: spacing.sm }]}>
          카카오를 연결하지 않으면 지금의 나로 다시 들어올 수 없고, 내가 올린 사진도 뺄 수 없게 돼요.
          {unsent ? ` ${unsent}` : ''}
        </Text>
        <SheetItem
          title="카카오 먼저 연결하기"
          icon="lock"
          onPress={() => {
            setOfferingKakao(false);
            startKakaoLogin('settings');
          }}
        />
        {camera.length > 0 && (
          <SheetItem
            title={`올리지 못한 사진 ${camera.length}장 휴대폰에 저장`}
            icon="download"
            onPress={() => void saveToPhone(camera)}
          />
        )}
        <SheetItem
          title="그냥 로그아웃"
          danger
          onPress={() => {
            setOfferingKakao(false);
            logout();
          }}
        />
      </Sheet>
    </Screen>
  );
}
