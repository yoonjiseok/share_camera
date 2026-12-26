import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../../api';
import { ApiError, errorMessage, serverMessage } from '../../api/errors';
import { isProfileComplete, useAuth } from '../../auth/AuthContext';
import { cleanNickname, isNicknameTaken } from '../../auth/nickname';
import { pinProblem } from '../../auth/pin';
import { SessionNicknameTaken } from '../../invite/enter';
import { isInviteCode } from '../../invite/link';
import { AgeCheck } from '../../ui/AgeCheck';
import { Button, EmptyState, ErrorState, Loading, Screen } from '../../ui/components';
import { LegalLinks } from '../../ui/LegalLinks';
import { PinField } from '../../ui/PinField';
import { ProfileFields } from '../../ui/ProfileFields';
import { Recover } from '../../ui/Recover';
import { SameName } from '../../ui/SameName';
import { GUTTER, spacing, type } from '../../ui/theme';

// The invite link and QR, {site}/i/{code}. With a session one tap joins; without one, a
// nickname, a colour and the age confirmation on this same screen.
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
  const [pin, setPinValue] = useState('');
  // "전에 참여했어요": only offered without a session.
  const [returning, setReturning] = useState(false);
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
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

  async function enter() {
    if (!code || !canSubmit || busy) return;
    const problem = !user && pin ? pinProblem(pin) : null;
    if (problem) return setFailure(problem);
    setBusy(true);
    setFailure(null);
    setNicknameError(null);
    // Whether the refusal is about entering the room or about saving the profile.
    let accepting = false;
    try {
      if (!user && profileColor) {
        const body = { nickname: trimmed, profileColor, ageConfirmed: true as const, ...(pin ? { pin } : {}) };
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

  function refused(error: unknown, accepting: boolean) {
    if (error instanceof SessionNicknameTaken) setSameName(true);
    else if (isNicknameTaken(error)) {
      if (accepting) setSameName(true);
      setNicknameError(errorMessage(error));
    } else if (isGone(error)) setGone(true);
    else if (error instanceof ApiError && error.code === 'KICKED_FROM_ROOM') {
      setKicked(true);
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    } else if (error instanceof ApiError && error.code === 'AGE_NOT_CONFIRMED') {
      // The server has no confirmation for this participant: ask on the form.
      setNeedsProfile(true);
      setFailure(errorMessage(error));
    } else setFailure(joinFailure(error));
    setBusy(false);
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

  if (returning && !user && code !== null) {
    return (
      <Recover
        code={code}
        roomName={preview.data.roomName ?? ''}
        onBack={() => setReturning(false)}
        onJoined={setJoinedRoomId}
        onGone={() => setGone(true)}
      />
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
        {!user && (
          <View style={{ gap: spacing.xs, marginTop: -spacing.sm }}>
            <Text style={type.label}>비밀번호 (선택)</Text>
            <PinField
              label="비밀번호 6자리 (선택)"
              placeholder="비밀번호 6자리 (선택)"
              value={pin}
              onChange={(value) => {
                setPinValue(value);
                setFailure(null);
              }}
            />
            <Text style={type.small}>다른 기기에서 이어서 쓸 때 필요해요</Text>
          </View>
        )}
        <AgeCheck checked={ageConfirmed} onToggle={() => setAgeConfirmed((value) => !value)} />
        <View style={{ flex: 1 }} />
        <View style={{ gap: spacing.sm }}>
          {notice}
          <Button title="들어가기" disabled={!canSubmit} loading={busy} onPress={() => void enter()} />
          {!user && <Button title="전에 참여했어요" variant="text" size="sm" onPress={() => setReturning(true)} />}
          <LegalLinks />
        </View>
      </ScrollView>
    </Screen>
  );
}

function isGone(error: unknown): boolean {
  return error instanceof ApiError && (error.code === 'NOT_FOUND' || error.code === 'INVITE_INVALID');
}

function joinFailure(error: unknown): string {
  if (error instanceof ApiError && error.code === 'ROOM_FULL') {
    return '방 인원이 가득 찼어요. 방을 만든 사람에게 알려 주세요.';
  }
  // Which rule a password broke, or what to wait for, is in the server's sentence.
  if (error instanceof ApiError && (error.code === 'VALIDATION' || error.code === 'RATE_LIMITED')) return serverMessage(error);
  return errorMessage(error);
}
