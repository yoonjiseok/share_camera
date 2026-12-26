import { useQuery } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../api';
import { ApiError, errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { inviteNext, startKakaoLogin } from '../auth/kakao';
import { PIN_LENGTH } from '../auth/pin';
import { recoveryFailure } from '../auth/recovery';
import { Avatar, Button, Header, Row, Screen } from './components';
import { Icon } from './Icon';
import { PinField } from './PinField';
import { SearchField } from './SearchField';
import { colors, GUTTER, spacing, type } from './theme';

type Props = {
  code: string;
  roomName: string;
  onBack: () => void;
  onJoined: (roomId: string) => void;
  // The invite stopped working meanwhile.
  onGone: () => void;
};

const SEARCH_FROM = 8;
const SHOWN_MEMBERS = 30;

const isGone = (error: unknown) =>
  error instanceof ApiError && (error.code === 'NOT_FOUND' || error.code === 'INVITE_INVALID');

// "전에 참여했어요": pick yourself from the room's members and enter your password, or log
// in with Kakao.
export function Recover({ code, roomName, onBack, onJoined, onGone }: Props) {
  const { recover } = useAuth();
  const [chosen, setChosen] = useState<string | null>(null);
  const [pin, setPin] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  // Members whose tries for today are used up, with the server's sentence.
  const [blocked, setBlocked] = useState<Record<string, string>>({});
  const members = useQuery({
    queryKey: ['membersWithPin', code],
    queryFn: () => api.listMembersWithPin(code),
    retry: false,
    staleTime: 0,
  });

  const gone = members.isError && isGone(members.error);
  useEffect(() => {
    if (gone) onGone();
  }, [gone, onGone]);

  async function submit() {
    if (!chosen || blocked[chosen] || pin.length < PIN_LENGTH || busy) return;
    setBusy(true);
    setFailure(null);
    try {
      onJoined((await recover(code, chosen, pin)).id);
    } catch (error) {
      if (isGone(error)) return onGone();
      // Wrong password, or locked for a while: the choice stays, the password is typed again.
      const result = recoveryFailure(error);
      if (result.blocked) setBlocked((before) => ({ ...before, [chosen]: result.message }));
      else setFailure(result.message);
      setPin('');
      setBusy(false);
    }
  }

  const list = members.data?.members ?? [];
  // A big event: find yourself by name rather than scrolling past hundreds.
  const [search, setSearch] = useState('');
  const matches = list.filter((member) => (member.nickname ?? '').toLowerCase().includes(search.trim().toLowerCase()));
  const shown = matches.slice(0, SHOWN_MEMBERS);

  return (
    <Screen>
      <Header title="전에 참여했어요" subtitle={roomName} onBack={onBack} />
      <ScrollView
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.xxl, gap: spacing.xxl }}
        keyboardShouldPersistTaps="handled">
        {members.isPending ? (
          <Text style={type.caption}>불러오는 중이에요…</Text>
        ) : members.isError ? (
          <View style={{ gap: spacing.md, alignItems: 'flex-start' }}>
            <Text style={type.caption}>{errorMessage(members.error)}</Text>
            <Button title="다시 시도" variant="outline" size="sm" onPress={() => void members.refetch()} />
          </View>
        ) : list.length === 0 ? (
          <Text style={type.caption}>비밀번호를 정한 사람만 여기서 돌아올 수 있어요.</Text>
        ) : (
          <View>
            <Text style={type.label}>내 닉네임을 골라 주세요</Text>
            {list.length > SEARCH_FROM && <SearchField label="닉네임 검색" value={search} onChange={setSearch} />}
            {shown.map((member, index) => {
              const selected = member.id === chosen;
              const name = member.nickname ?? '새 친구';
              return (
                <Row
                  key={member.id}
                  last={index === shown.length - 1}
                  label={selected ? `${name}, 선택됨` : name}
                  onPress={() => {
                    if (selected) return;
                    setChosen(member.id);
                    setPin('');
                    setFailure(null);
                  }}>
                  <Avatar nickname={member.nickname} color={member.profileColor} size={28} />
                  <Text numberOfLines={1} style={[selected ? type.bodyMedium : type.body, { flex: 1 }]}>
                    {name}
                  </Text>
                  {selected && <Icon name="check" size={16} color={colors.ink} />}
                </Row>
              );
            })}
            {matches.length > shown.length && (
              <Text style={[type.small, { paddingTop: spacing.sm }]}>
                {matches.length - shown.length}명이 더 있어요. 닉네임을 검색해 주세요.
              </Text>
            )}
          </View>
        )}

        {chosen && blocked[chosen] ? (
          <Text role="alert" accessibilityLiveRegion="polite" style={[type.body, { color: colors.ink }]}>
            {blocked[chosen]}
          </Text>
        ) : chosen ? (
          <View style={{ gap: spacing.md }}>
            <PinField
              key={chosen}
              autoFocus
              autoComplete="current-password"
              label="비밀번호 6자리"
              placeholder="비밀번호 6자리"
              value={pin}
              onChange={setPin}
              onSubmit={() => void submit()}
            />
            {failure && (
              <Text role="alert" accessibilityLiveRegion="polite" style={[type.caption, { color: colors.ink }]}>
                {failure}
              </Text>
            )}
            <Button title="다시 들어가기" disabled={pin.length < PIN_LENGTH} loading={busy} onPress={() => void submit()} />
          </View>
        ) : null}

        <View style={{ gap: spacing.sm }}>
          <Text style={[type.caption, { textAlign: 'center' }]}>카카오를 연결해 뒀다면</Text>
          <Button title="카카오로 로그인" variant="outline" size="md" onPress={() => startKakaoLogin(inviteNext(code))} />
        </View>
      </ScrollView>
    </Screen>
  );
}
