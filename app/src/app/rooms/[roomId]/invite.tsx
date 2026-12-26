import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, FlatList, Text, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';

import { api } from '../../../api';
import { ApiError, errorMessage, serverMessage } from '../../../api/errors';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { windowState } from '../../../plan/dates';
import { Alert } from '../../../ui/alert';
import { Avatar, Button, ErrorState, Header, Loading, Row, Screen, Section } from '../../../ui/components';
import { formatDate } from '../../../ui/format';
import { copyLink, shareLink } from '../../../ui/share';
import { colors, GUTTER, spacing, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';
import { PhotoActions } from '../../../upload/PhotoActions';

const JUST_JOINED_MS = 5 * 60_000;

export default function RoomInviteScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const back = useBack(`/rooms/${roomId}`);
  const queryClient = useQueryClient();
  const focused = useIsFocused();
  const [copied, setCopied] = useState(false);

  // Reloads while open, so friends appear in the list as they join.
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId),
    refetchInterval: focused ? OPEN_GATHERING_POLL_MS : false,
  });
  const invite = useQuery({ queryKey: ['invite', roomId], queryFn: () => api.getCurrentInvite(roomId) });

  const createInvite = useMutation({
    mutationFn: () => api.createInvite(roomId),
    onSuccess: (created) => queryClient.setQueryData(['invite', roomId], created),
    onError: (error) => Alert.alert('초대 링크를 만들지 못했어요', errorMessage(error)),
  });

  const start = useMutation({
    mutationFn: () => api.startGathering(roomId),
    onSuccess: (gathering) => {
      void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      router.replace(`/gatherings/${gathering.id}`);
    },
    onError: (error) => {
      if (error instanceof ApiError && error.code === 'GATHERING_ALREADY_OPEN') void room.refetch();
      Alert.alert('모임을 시작하지 못했어요', errorMessage(error));
    },
  });

  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, members, memberCount, maxMembers, openGathering, prepaid, plan, createdByMe } = room.data;
  // In an event room only its creator may replace the link.
  const mayReplaceLink = plan !== 'prepaid' || createdByMe;
  // An event room has its one gathering: nothing to start, and uploads only inside its window.
  const uploading = prepaid ? windowState(prepaid) === 'during' : true;

  function confirmNewInvite() {
    Alert.alert('새 링크를 만들까요?', '이전에 보낸 링크와 QR은 더 이상 쓸 수 없어요.', [
      { text: '취소', style: 'cancel' },
      { text: '새 링크 만들기', onPress: () => createInvite.mutate() },
    ]);
  }

  async function copy(url: string) {
    if (await copyLink(url)) {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    }
  }

  return (
    <Screen>
      <Header onBack={back} />
      {/* A list, so that an event's hundreds of guests are rendered as they are scrolled to. */}
      <FlatList
        data={members}
        keyExtractor={(member) => member.userId}
        contentContainerStyle={{ paddingBottom: spacing.xxl }}
        ListHeaderComponent={
          <>
        <Section style={{ gap: spacing.xs, alignItems: 'center', paddingTop: spacing.sm }}>
          <Text accessibilityRole="header" style={[type.title, { textAlign: 'center' }]}>
            {name}
          </Text>
          <Text style={[type.caption, { textAlign: 'center' }]}>친구가 이 QR을 찍으면 바로 방에 들어와요</Text>
        </Section>

        <View style={{ alignItems: 'center', justifyContent: 'center', gap: spacing.md, minHeight: 268, paddingVertical: spacing.xxl }}>
          {invite.data ? (
            <>
              <View accessibilityRole="image" accessibilityLabel="초대 QR 코드">
                <QRCode value={invite.data.url} size={168} color={colors.ink} backgroundColor={colors.surface} />
              </View>
              <View style={{ alignItems: 'center', marginTop: spacing.xs }}>
                <Text style={type.small}>휴대폰 기본 카메라로 찍으면 열려요</Text>
                <Text style={type.small}>{formatDate(invite.data.expiresAt)}까지 쓸 수 있어요</Text>
              </View>
            </>
          ) : invite.isError ? (
            <>
              <Text style={[type.caption, { textAlign: 'center' }]}>{serverMessage(invite.error)}</Text>
              <Button title="다시 시도" variant="outline" size="md" onPress={() => void invite.refetch()} />
            </>
          ) : (
            <ActivityIndicator accessibilityLabel="불러오는 중" size="small" color={colors.grey} />
          )}
        </View>

        {invite.data && (
          <Section>
            <View style={{ flexDirection: 'row', gap: spacing.sm }}>
              <Button
                title="친구에게 링크 보내기"
                variant="outline"
                size="md"
                style={{ flex: 1.4 }}
                onPress={() => void shareLink(invite.data.url, name)}
              />
              <Button
                title={copied ? '복사했어요' : '링크 복사'}
                variant="outline"
                size="md"
                style={{ flex: 1 }}
                onPress={() => void copy(invite.data.url)}
              />
            </View>
            {mayReplaceLink && (
              <Button
                title="새 링크 만들기"
                variant="text"
                size="sm"
                loading={createInvite.isPending}
                onPress={confirmNewInvite}
              />
            )}
          </Section>
        )}

        <Text accessibilityRole="header" style={[type.label, { paddingHorizontal: GUTTER, marginTop: spacing.xl }]}>
          들어온 친구 {memberCount}명 <Text style={type.caption}>/ 최대 {maxMembers}명</Text>
        </Text>
          </>
        }
        renderItem={({ item: member, index }) => (
          <Section>
            <Row last={index === members.length - 1}>
              <Avatar nickname={member.nickname} color={member.profileColor} size={28} />
              <Text numberOfLines={1} style={[type.body, { flex: 1 }]}>
                {member.nickname ?? '새 친구'}
              </Text>
              <Text style={type.small}>
                {room.dataUpdatedAt - new Date(member.joinedAt).getTime() < JUST_JOINED_MS ? '방금 들어옴' : '들어옴'}
              </Text>
            </Row>
          </Section>
        )}
      />
      <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.lg }}>
        {prepaid ? (
          uploading && openGathering ? (
            <PhotoActions gatheringId={openGathering.id} onDone={() => router.dismissTo(`/rooms/${roomId}`)} />
          ) : (
            <Button title="행사 앨범 보기" onPress={() => router.dismissTo(`/rooms/${roomId}`)} />
          )
        ) : openGathering ? (
          <PhotoActions gatheringId={openGathering.id} onDone={() => router.replace(`/gatherings/${openGathering.id}`)} />
        ) : (
          <Button title="모임 시작하기" loading={start.isPending} onPress={() => start.mutate()} />
        )}
      </View>
    </Screen>
  );
}
