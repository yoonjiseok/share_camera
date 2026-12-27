import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, FlatList, Pressable, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage, isRoomClosed, isRoomDeleted } from '../../../api/errors';
import type { Member, MemberSort } from '../../../api/types';
import { useAuth } from '../../../auth/AuthContext';
import { MEMBER_SEARCH_MAX_LENGTH } from '../../../constants';
import { NewLinkSuggestion } from '../../../room/NewLinkSuggestion';
import { refreshRoom } from '../../../room/remove';
import { RoomClosed } from '../../../room/RoomClosed';
import { useMembers } from '../../../room/useMembers';
import { Alert } from '../../../ui/alert';
import {
  Avatar,
  Button,
  Chevron,
  Chip,
  ErrorState,
  Header,
  Loading,
  Row,
  Screen,
  Section,
  Sheet,
  SheetItem,
} from '../../../ui/components';
import { formatDate } from '../../../ui/format';
import { Icon } from '../../../ui/Icon';
import { SearchField } from '../../../ui/SearchField';
import { colors, GUTTER, spacing, TOUCH, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';
import { useDebounced } from '../../../ui/useDebounced';

const nameOf = (person: { nickname: string | null }) => person.nickname ?? '새 친구';

// "참여자": everyone in the room, searchable. The room's creator can take out all of a
// person's photos, kick them, and undo a kick; for others the list is read-only.
export default function RoomMembersScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const back = useBack(`/rooms/${roomId}/manage`);
  const queryClient = useQueryClient();
  const { state } = useAuth();
  const myId = state.status === 'signedIn' ? state.user.id : '';
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<MemberSort>('joined');
  // The person whose menu or kick sheet is open.
  const [chosen, setChosen] = useState<{ member: Member; step: 'menu' | 'kick' } | null>(null);
  const [withPhotos, setWithPhotos] = useState(false);
  const [showKicked, setShowKicked] = useState(false);

  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });
  const moderator = room.data?.createdByMe === true;
  const list = useMembers(roomId, { q: useDebounced(search.trim()), sort });
  const kicked = useQuery({
    queryKey: ['kicked', roomId],
    queryFn: () => api.listKicked(roomId),
    enabled: moderator,
  });

  const fail = (title: string) => (error: unknown) => {
    if (!isRoomClosed(error)) Alert.alert(title, errorMessage(error));
  };
  // Also after a failure: the server removes in batches, so some may be gone already.
  const refresh = () => refreshRoom(queryClient, roomId);

  const removeAll = useMutation({
    mutationFn: (member: Member) => api.removeMemberPhotos(roomId, member.userId),
    onError: fail('사진을 다 빼지 못했어요'),
    onSettled: refresh,
  });
  const kick = useMutation({
    mutationFn: (input: { userId: string; removePhotos: boolean }) => api.kick(roomId, input.userId, input.removePhotos),
    onSuccess: () => setChosen(null),
    onError: fail('내보내지 못했어요'),
    onSettled: refresh,
  });
  const undo = useMutation({
    mutationFn: (userId: string) => api.undoKick(roomId, userId),
    onError: fail('취소하지 못했어요'),
    onSettled: refresh,
  });
  const busy = removeAll.isPending || kick.isPending || undo.isPending;

  const errors = [room.error, list.error, kicked.error];
  if (errors.some(isRoomClosed)) return <RoomClosed roomId={roomId} deleted={errors.some(isRoomDeleted)} />;
  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const out = moderator ? (kicked.data?.participants ?? []) : [];
  const member = chosen?.member;

  function confirmRemoveAll(target: Member) {
    setChosen(null);
    Alert.alert(
      `${nameOf(target)}님의 사진 ${target.photoCount}장을 모두 뺄까요?`,
      '이 방의 모든 모임에서 사라지고 서버에서 지워져요. 되돌릴 수 없어요.',
      [
        { text: '취소', style: 'cancel' },
        { text: `${target.photoCount}장 빼기`, style: 'destructive', onPress: () => removeAll.mutate(target) },
      ],
    );
  }

  function confirmUndo(userId: string, name: string) {
    Alert.alert(
      `${name}님의 내보내기를 취소할까요?`,
      '뺀 사진은 되살아나지 않아요. 다시 함께하려면 초대 링크로 들어와야 해요.',
      [
        { text: '닫기', style: 'cancel' },
        { text: '내보내기 취소', onPress: () => undo.mutate(userId) },
      ],
    );
  }

  const header = (
    <View>
      <Section style={{ gap: spacing.xs }}>
        <SearchField label="닉네임 검색" value={search} onChange={setSearch} maxLength={MEMBER_SEARCH_MAX_LENGTH} />
        <View style={{ flexDirection: 'row', gap: 6 }}>
          <Chip label="들어온 순" selected={sort === 'joined'} onPress={() => setSort('joined')} />
          <Chip label="사진 많은 순" selected={sort === 'photos'} onPress={() => setSort('photos')} />
        </View>
      </Section>
      {removeAll.isPending && (
        <Section style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 36 }}>
          <ActivityIndicator size="small" color={colors.grey} />
          <Text accessibilityLiveRegion="polite" style={type.caption}>
            {nameOf(removeAll.variables)}님의 사진을 빼는 중이에요
          </Text>
        </Section>
      )}
      {room.data.inviteLinkPredatesKick && <NewLinkSuggestion roomId={roomId} />}
      {out.length > 0 && (
        <Section>
          <Row
            last={!showKicked}
            label={`내보낸 사람 ${out.length}명 ${showKicked ? '접기' : '보기'}`}
            onPress={() => setShowKicked(!showKicked)}>
            <Text style={[type.body, { flex: 1 }]}>내보낸 사람</Text>
            <Text style={type.caption}>{out.length}명</Text>
            <View style={{ transform: [{ rotate: showKicked ? '90deg' : '0deg' }] }}>
              <Chevron />
            </View>
          </Row>
          {showKicked &&
            out.map((person) => (
              <Row key={person.userId}>
                <Avatar nickname={person.nickname} color={person.profileColor} size={28} />
                <View style={{ flex: 1, minWidth: 0 }}>
                  <Text numberOfLines={1} style={type.body}>
                    {nameOf(person)}
                  </Text>
                  <Text numberOfLines={1} style={type.small}>
                    {formatDate(person.kickedAt)} 내보냄 · 남은 사진 {person.photoCount}장
                  </Text>
                </View>
                <Button
                  title="내보내기 취소"
                  label={`${nameOf(person)} 내보내기 취소`}
                  variant="outline"
                  size="sm"
                  disabled={busy}
                  onPress={() => confirmUndo(person.userId, nameOf(person))}
                />
              </Row>
            ))}
        </Section>
      )}
    </View>
  );

  return (
    <Screen>
      <Header title="참여자" subtitle={`${room.data.memberCount}명`} onBack={back} />
      <FlatList
        data={list.members}
        keyExtractor={(item) => item.userId}
        ListHeaderComponent={header}
        keyboardShouldPersistTaps="handled"
        contentContainerStyle={{ paddingBottom: spacing.huge }}
        onEndReached={list.loadMore}
        onEndReachedThreshold={0.6}
        ListEmptyComponent={
          list.isPending || list.isError ? undefined : (
            <Text style={[type.caption, { paddingHorizontal: GUTTER, paddingVertical: spacing.lg }]}>찾는 닉네임이 없어요.</Text>
          )
        }
        ListFooterComponent={
          list.isError ? (
            <Section style={{ alignItems: 'flex-start', gap: spacing.sm, paddingTop: spacing.md }}>
              <Text style={type.caption}>{errorMessage(list.error)}</Text>
              <Button title="다시 시도" variant="outline" size="sm" onPress={() => void list.refetch()} />
            </Section>
          ) : list.isPending || list.isFetchingNextPage ? (
            <ActivityIndicator accessibilityLabel="불러오는 중" size="small" color={colors.grey} style={{ margin: spacing.lg }} />
          ) : undefined
        }
        renderItem={({ item, index }) => {
          const tags = [item.userId === myId && '나', item.isCreator && '방 만든 사람'].filter(Boolean).join(' · ');
          const detail = `${formatDate(item.joinedAt)} 들어옴 · 사진 ${item.photoCount}장`;
          // Nothing can be done about oneself.
          const manageable = moderator && item.userId !== myId;
          return (
            <Section>
              <Row
                last={index === list.members.length - 1}
                label={`${nameOf(item)}${tags ? `, ${tags}` : ''}, ${detail}${manageable ? ', 관리' : ''}`}
                onPress={manageable && !busy ? () => setChosen({ member: item, step: 'menu' }) : undefined}>
                <Avatar nickname={item.nickname} color={item.profileColor} size={28} />
                <View style={{ flex: 1, minWidth: 0, paddingVertical: spacing.sm }}>
                  <Text numberOfLines={1} style={type.body}>
                    {nameOf(item)}
                    {tags ? <Text style={type.small}>  {tags}</Text> : null}
                  </Text>
                  <Text numberOfLines={1} style={type.small}>
                    {detail}
                  </Text>
                </View>
                {manageable && <Icon name="more" size={18} color={colors.faint} strokeWidth={2.5} />}
              </Row>
            </Section>
          );
        }}
      />

      <Sheet visible={chosen?.step === 'menu'} title={member ? nameOf(member) : undefined} onClose={() => setChosen(null)}>
        {member && member.photoCount > 0 && (
          <SheetItem title={`사진 모두 빼기 (${member.photoCount}장)`} icon="trash" danger onPress={() => confirmRemoveAll(member)} />
        )}
        {member && (
          <SheetItem
            title="내보내기"
            icon="block"
            danger
            onPress={() => {
              setWithPhotos(false);
              setChosen({ member, step: 'kick' });
            }}
          />
        )}
      </Sheet>

      <Sheet
        visible={chosen?.step === 'kick'}
        title={member ? `${nameOf(member)}님을 내보낼까요?` : undefined}
        onClose={() => !kick.isPending && setChosen(null)}>
        {member && (
          <View style={{ gap: spacing.md }}>
            <Text style={type.caption}>내보낸 사람은 이 방에 다시 들어올 수 없어요. 올리는 중인 사진은 올라가지 않아요.</Text>
            {member.photoCount > 0 && (
              <Pressable
                accessibilityRole="checkbox"
                accessibilityLabel="올린 사진도 함께 빼기"
                aria-checked={withPhotos}
                disabled={kick.isPending}
                onPress={() => setWithPhotos((value) => !value)}
                style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.md, minHeight: TOUCH }}>
                <View
                  style={{
                    width: 22,
                    height: 22,
                    borderRadius: 11,
                    borderWidth: 1.5,
                    borderColor: withPhotos ? colors.ink : colors.lineStrong,
                    backgroundColor: withPhotos ? colors.ink : colors.surface,
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}>
                  {withPhotos && <Icon name="check" size={13} color={colors.surface} strokeWidth={2} />}
                </View>
                <View style={{ flex: 1 }}>
                  <Text style={type.body}>올린 사진도 함께 빼기 ({member.photoCount}장)</Text>
                  {withPhotos && <Text style={type.small}>뺀 사진은 되돌릴 수 없어요</Text>}
                </View>
              </Pressable>
            )}
            <View style={{ gap: spacing.xs }}>
              <Button
                title="내보내기"
                variant="danger"
                size="md"
                loading={kick.isPending}
                onPress={() => kick.mutate({ userId: member.userId, removePhotos: withPhotos })}
              />
              <Button title="취소" variant="text" size="md" disabled={kick.isPending} onPress={() => setChosen(null)} />
            </View>
          </View>
        )}
      </Sheet>
    </Screen>
  );
}
