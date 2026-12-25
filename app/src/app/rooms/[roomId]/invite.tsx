import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, ScrollView, Text, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';

import { api } from '../../../api';
import { ApiError, errorMessage } from '../../../api/errors';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { Alert } from '../../../ui/alert';
import { Avatar, Button, ErrorState, Header, Loading, Row, Screen, styles } from '../../../ui/components';
import { formatDate } from '../../../ui/format';
import { copyLink, shareLink } from '../../../ui/share';
import { colors, radius, spacing, type } from '../../../ui/theme';

const JUST_JOINED_MS = 5 * 60_000;

export default function RoomInviteScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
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
      router.replace(`/gatherings/${gathering.id}/camera`);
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

  const { name, members, memberCount, maxMembers, openGathering } = room.data;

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
      <Header onBack={() => router.back()} />
      <ScrollView contentContainerStyle={{ paddingHorizontal: spacing.xl, paddingBottom: spacing.lg, gap: spacing.lg }}>
        <View style={{ gap: spacing.xs }}>
          <Text accessibilityRole="header" style={type.title}>
            {name}
          </Text>
          <Text style={[type.caption, { fontSize: 14 }]}>친구가 이 QR을 찍으면 바로 방에 들어와요</Text>
        </View>

        <View
          style={{
            backgroundColor: colors.surface,
            borderRadius: radius.xl,
            padding: spacing.xl,
            alignItems: 'center',
            gap: 10,
            minHeight: 240,
            justifyContent: 'center',
          }}>
          {invite.data ? (
            <>
              <View accessibilityRole="image" accessibilityLabel="초대 QR 코드">
                <QRCode value={invite.data.url} size={176} color={colors.ink} backgroundColor={colors.surface} />
              </View>
              <Text style={type.caption}>기본 카메라로 찍어도 열려요</Text>
              <Text style={type.small}>{formatDate(invite.data.expiresAt)}까지 쓸 수 있어요</Text>
            </>
          ) : invite.isError ? (
            <>
              <Text style={[type.caption, { textAlign: 'center' }]}>{errorMessage(invite.error)}</Text>
              <Button title="다시 시도" variant="outline" size="md" onPress={() => void invite.refetch()} />
            </>
          ) : (
            <ActivityIndicator accessibilityLabel="불러오는 중" color={colors.accent} />
          )}
        </View>

        {invite.data && (
          <View style={{ gap: spacing.sm }}>
            <Button
              title="친구에게 링크 보내기"
              variant="dark"
              size="md"
              style={{ minHeight: 52 }}
              onPress={() => shareLink(invite.data.url)}
            />
            <Button
              title={copied ? '복사했어요' : '링크 복사'}
              variant="outline"
              size="md"
              onPress={() => void copy(invite.data.url)}
            />
            <Button
              title="새 링크 만들기"
              variant="text"
              size="sm"
              loading={createInvite.isPending}
              onPress={confirmNewInvite}
            />
          </View>
        )}

        <View style={{ gap: spacing.xs }}>
          <Text accessibilityRole="header" style={type.label}>
            들어온 친구 {memberCount}명 <Text style={type.caption}>/ 최대 {maxMembers}명</Text>
          </Text>
          <View style={styles.list}>
            {members.map((member, index) => (
              <Row key={member.userId} last={index === members.length - 1}>
                <Avatar nickname={member.nickname} color={member.profileColor} />
                <Text numberOfLines={1} style={[type.bodyMedium, { flex: 1 }]}>
                  {member.nickname ?? '새 친구'}
                </Text>
                <Text style={type.caption}>
                  {room.dataUpdatedAt - new Date(member.joinedAt).getTime() < JUST_JOINED_MS ? '방금 들어옴' : '들어옴'}
                </Text>
              </Row>
            ))}
          </View>
        </View>
      </ScrollView>
      <View style={{ paddingHorizontal: spacing.lg, paddingTop: spacing.md, paddingBottom: spacing.lg }}>
        {openGathering ? (
          <Button
            title="카메라 열기"
            icon="camera"
            onPress={() => router.replace(`/gatherings/${openGathering.id}/camera`)}
          />
        ) : (
          <Button title="모임 시작하기" loading={start.isPending} onPress={() => start.mutate()} />
        )}
      </View>
    </Screen>
  );
}
