import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../../api';
import { ApiError, errorMessage } from '../../api/errors';
import { isProfileComplete, useAuth } from '../../auth/AuthContext';
import { inviteNext, startKakaoLogin } from '../../auth/kakao';
import { cleanNickname } from '../../auth/nickname';
import { type GuestStep, isGone, nextGuestStep, refusal } from '../../invite/entry';
import { acceptsOnReturn, clearKakaoReturn, peekKakaoReturn } from '../../invite/kakaoReturn';
import { isInviteCode } from '../../invite/link';
import { AgeCheck } from '../../ui/AgeCheck';
import { Button, EmptyState, ErrorState, Loading, Screen } from '../../ui/components';
import { LegalLinks } from '../../ui/LegalLinks';
import { ProfileFields } from '../../ui/ProfileFields';
import { SameName } from '../../ui/SameName';
import { colors, GUTTER, spacing, type } from '../../ui/theme';

// The invite link and QR, {site}/i/{code}. With a session one tap joins. Without one: Kakao,
// or (after a warning) a nickname, a colour and the age confirmation on this same screen.
export default function InviteScreen() {
  const params = useLocalSearchParams<{ code: string }>();
  const code = isInviteCode(params.code) ? params.code : null;
  const router = useRouter();
  const queryClient = useQueryClient();
  const { state, join, updateProfile } = useAuth();
  const user = state.status === 'signedIn' ? state.user : null;
  // Whether the form is needed is settled when the screen opens, so it does not vanish
  // while joining creates the session.
  const [needsProfile, setNeedsProfile] = useState(() => !user || !isProfileComplete(user));

  const [nickname, setNickname] = useState(user?.nickname ?? '');
  const [profileColor, setProfileColor] = useState<string | null>(user?.profileColor ?? null);
  const [ageConfirmed, setAgeConfirmed] = useState(false);
  // Only used without a session.
  const [step, setStep] = useState<GuestStep>('choose');
  // Set when this screen is opened again after the Kakao login it started.
  const [returned] = useState(() => (code ? peekKakaoReturn(code) : null));
  // Back from Kakao with a finished profile: in without another tap.
  const [autoAccept] = useState(() => acceptsOnReturn(returned, user !== null && isProfileComplete(user)));
  const [busy, setBusy] = useState(autoAccept);
  const [failure, setFailure] = useState<string | null>(returned?.failure ?? null);
  const [gone, setGone] = useState(false);
  // The room's creator kicked this participant: no form and no button to try again.
  const [kicked, setKicked] = useState(false);
  const [joinedRoomId, setJoinedRoomId] = useState<string | null>(null);
  const [nicknameError, setNicknameError] = useState<string | null>(null);
  // The room has a member with this participant's nickname: ask for another.
  const [sameName, setSameName] = useState(false);

  const preview = useQuery({
    queryKey: ['invitePreview', code],
    queryFn: () => api.getInvitePreview(code as string),
    enabled: code !== null,
    retry: false,
  });

  const ready = user !== null && isProfileComplete(user);
  // Into the room once the session is in place, with the room list behind it.
  useEffect(() => {
    if (!joinedRoomId || !ready) return;
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    router.dismissTo('/');
    router.push(`/rooms/${joinedRoomId}`);
  }, [joinedRoomId, ready, router, queryClient]);

  // Also when the session ended while the screen was open (signed out elsewhere).
  const showForm = needsProfile || !user;
  const trimmed = cleanNickname(nickname);
  const canSubmit = !showForm || Boolean(trimmed && profileColor && ageConfirmed);

  function refused(error: unknown, accepting: boolean) {
    const reason = refusal(error, accepting);
    if (reason.type === 'sameName') {
      setSameName(true);
      setNicknameError(reason.message);
    } else if (reason.type === 'nickname') setNicknameError(reason.message);
    else if (reason.type === 'gone') setGone(true);
    else if (reason.type === 'kicked') {
      setKicked(true);
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    } else {
      // The server has no confirmation for this participant: ask on the form.
      if (reason.type === 'ageNeeded') setNeedsProfile(true);
      setFailure(reason.message);
    }
    setBusy(false);
  }

  async function enter() {
    if (!code || !canSubmit || busy) return;
    setBusy(true);
    setFailure(null);
    setNicknameError(null);
    // Whether the refusal is about entering the room or about saving the profile.
    let accepting = false;
    try {
      if (!user && profileColor) {
        const body = { nickname: trimmed, profileColor, ageConfirmed: true as const };
        setJoinedRoomId((await join(code, body)).id);
      } else {
        if (showForm && profileColor) await updateProfile({ nickname: trimmed, profileColor, ageConfirmed: true });
        accepting = true;
        setJoinedRoomId((await api.acceptInvite(code)).id);
      }
    } catch (error) {
      refused(error, accepting);
    }
  }

  const handledReturn = useRef(false);
  useEffect(() => {
    if (!returned || handledReturn.current) return;
    handledReturn.current = true;
    clearKakaoReturn();
    if (!autoAccept) return;
    api.acceptInvite(returned.code).then(
      (room) => setJoinedRoomId(room.id),
      (error: unknown) => refused(error, true),
    );
    // Runs once, with what the screen opened with.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // From the "같은 이름" step: the new name first, which changes it in every room, then in.
  async function renameAndEnter(name: string) {
    if (!code || busy) return;
    setBusy(true);
    setFailure(null);
    setNicknameError(null);
    let accepting = false;
    try {
      await updateProfile({ nickname: name });
      accepting = true;
      setJoinedRoomId((await api.acceptInvite(code)).id);
    } catch (error) {
      refused(error, accepting);
    }
  }

  const goHome = () => router.replace('/');

  if (joinedRoomId) return <Loading />;
  if (code !== null && preview.isPending) return <Loading />;
  if (code !== null && preview.isError && !isGone(preview.error)) {
    return <ErrorState message={errorMessage(preview.error)} onRetry={() => void preview.refetch()} />;
  }
  if (gone || !preview.data?.valid) {
    return (
      <Screen>
        <EmptyState
          title="쓸 수 없는 초대예요"
          message={'링크가 만료됐거나 새 링크로 바뀌었어요.\n친구에게 새 링크를 부탁해 주세요.'}>
          <Button title="닫기" variant="outline" size="md" onPress={goHome} style={{ marginTop: spacing.lg }} />
        </EmptyState>
      </Screen>
    );
  }

  if (kicked) {
    return (
      <Screen>
        <EmptyState title="들어갈 수 없는 방이에요" message={errorMessage(new ApiError(403, 'KICKED_FROM_ROOM'))}>
          <Button title="닫기" variant="outline" size="md" onPress={goHome} style={{ marginTop: spacing.lg }} />
        </EmptyState>
      </Screen>
    );
  }

  if (sameName && user) {
    return (
      <SameName
        currentName={user.nickname ?? ''}
        busy={busy}
        nicknameError={nicknameError}
        notice={failure}
        onChangeName={() => setNicknameError(null)}
        onSave={(name) => void renameAndEnter(name)}
        onLater={goHome}
      />
    );
  }

  const heading = (
    <View style={{ alignItems: 'center', gap: spacing.sm }}>
      <Text style={type.label}>초대받은 모임방</Text>
      <Text accessibilityRole="header" style={[type.display, { textAlign: 'center' }]}>
        {preview.data.roomName}
      </Text>
      <Text style={type.caption}>친구 {preview.data.memberCount}명이 함께하고 있어요</Text>
    </View>
  );
  const notice = failure && (
    <Text accessibilityLiveRegion="polite" role="alert" style={[type.caption, { textAlign: 'center' }]}>
      {failure}
    </Text>
  );

  if (!user && step !== 'form' && code !== null) {
    const kakao = () => startKakaoLogin(inviteNext(code));
    return (
      <Screen style={{ paddingHorizontal: GUTTER, paddingBottom: spacing.lg }}>
        <View style={{ flex: 1, justifyContent: 'center' }}>{heading}</View>
        <View style={{ gap: spacing.sm }}>
          {notice}
          {step === 'choose' ? (
            <>
              <Button title="카카오로 들어가기" onPress={kakao} />
              <Text style={[type.small, { textAlign: 'center' }]}>다른 기기에서도 내 사진을 찾을 수 있어요</Text>
              <Button title="로그인 없이 들어가기" variant="text" size="sm" onPress={() => setStep(nextGuestStep)} />
            </>
          ) : (
            <>
              <Text
                accessibilityLiveRegion="polite"
                style={[type.body, { color: colors.grey, textAlign: 'center', marginBottom: spacing.sm }]}>
                이 브라우저의 기록을 지우거나 다른 기기에서 열면 다시 찾을 수 없어요. 올린 사진도 직접 뺄 수 없게 돼요.
              </Text>
              <Button title="카카오로 들어가기" onPress={kakao} />
              <Button title="그래도 들어가기" variant="outline" onPress={() => setStep(nextGuestStep)} />
            </>
          )}
          <LegalLinks />
        </View>
      </Screen>
    );
  }

  if (!showForm) {
    return (
      <Screen style={{ paddingHorizontal: GUTTER, paddingBottom: spacing.lg }}>
        <View style={{ flex: 1, justifyContent: 'center' }}>{heading}</View>
        <View style={{ gap: spacing.xs }}>
          {notice}
          <Button title="방에 들어가기" onPress={() => void enter()} loading={busy} />
          <Button title="나중에 할게요" variant="text" size="sm" onPress={goHome} />
        </View>
      </Screen>
    );
  }

  return (
    <Screen>
      <ScrollView
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingTop: spacing.xxxl, paddingBottom: spacing.lg, gap: spacing.xxxl, flexGrow: 1 }}
        keyboardShouldPersistTaps="handled">
        {heading}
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
        <View style={{ gap: spacing.sm }}>
          {notice}
          <Button title="들어가기" disabled={!canSubmit} loading={busy} onPress={() => void enter()} />
          <LegalLinks />
        </View>
      </ScrollView>
    </Screen>
  );
}
