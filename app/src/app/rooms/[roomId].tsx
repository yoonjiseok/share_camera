import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Stack, useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, RefreshControl, ScrollView, Text, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';

import { api } from '../../api';
import { ApiError, errorMessage } from '../../api/errors';
import type { Gathering } from '../../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../../constants';
import {
  Avatar,
  Button,
  Card,
  ErrorState,
  Loading,
  SectionTitle,
  styles,
  TextPrompt,
} from '../../ui/components';
import { Alert } from '../../ui/alert';
import { shareLink } from '../../ui/share';
import { colors, spacing } from '../../ui/theme';
import { useRefetchOnFocus } from '../../ui/useRefetchOnFocus';

export default function RoomScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [renaming, setRenaming] = useState(false);

  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });
  const gatherings = useQuery({
    queryKey: ['gatherings', roomId],
    queryFn: () => api.listGatherings(roomId),
  });
  const invite = useQuery({
    queryKey: ['invite', roomId],
    queryFn: () => api.getCurrentInvite(roomId),
  });

  const reload = () => {
    void room.refetch();
    void gatherings.refetch();
  };
  useRefetchOnFocus(reload);

  const refreshAll = () => {
    void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['gatherings', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
  };

  const rename = useMutation({
    mutationFn: (name: string) => api.renameRoom(roomId, name),
    onSuccess: () => {
      setRenaming(false);
      refreshAll();
    },
    onError: (error) => Alert.alert('이름을 바꾸지 못했어요', errorMessage(error)),
  });

  const leave = useMutation({
    mutationFn: () => api.leaveRoom(roomId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      router.dismissTo('/');
    },
    onError: (error) => Alert.alert('방에서 나가지 못했어요', errorMessage(error)),
  });

  const createInvite = useMutation({
    mutationFn: () => api.createInvite(roomId),
    onSuccess: (created) => queryClient.setQueryData(['invite', roomId], created),
    onError: (error) => Alert.alert('초대 링크를 만들지 못했어요', errorMessage(error)),
  });

  const start = useMutation({
    mutationFn: () => api.startGathering(roomId),
    onSuccess: refreshAll,
    onError: (error) => {
      // Someone else started one first; show it.
      if (error instanceof ApiError && error.code === 'GATHERING_ALREADY_OPEN') refreshAll();
      Alert.alert('모임을 시작하지 못했어요', errorMessage(error));
    },
  });

  const end = useMutation({
    mutationFn: (gatheringId: string) => api.endGathering(gatheringId),
    onSuccess: refreshAll,
    onError: (error) => {
      refreshAll();
      Alert.alert('모임을 끝내지 못했어요', errorMessage(error));
    },
  });

  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, members, memberCount, maxMembers, openGathering } = room.data;
  const pastGatherings = (gatherings.data?.gatherings ?? []).filter((g) => g.status === 'closed');

  function confirmNewInvite() {
    Alert.alert('새 링크를 만들까요?', '이전에 보낸 링크와 QR은 더 이상 쓸 수 없어요.', [
      { text: '취소', style: 'cancel' },
      { text: '새 링크 만들기', onPress: () => createInvite.mutate() },
    ]);
  }

  function confirmEnd(gathering: Gathering) {
    Alert.alert('모임을 끝낼까요?', '끝낸 뒤에는 이 모임에 이어서 찍을 수 없어요.', [
      { text: '취소', style: 'cancel' },
      { text: '모임 끝내기', onPress: () => end.mutate(gathering.id) },
    ]);
  }

  function confirmLeave() {
    Alert.alert('방에서 나갈까요?', '내가 올린 사진은 방에 그대로 남아요.', [
      { text: '취소', style: 'cancel' },
      { text: '나가기', style: 'destructive', onPress: () => leave.mutate() },
    ]);
  }

  return (
    <ScrollView
      style={styles.screen}
      contentContainerStyle={styles.content}
      refreshControl={
        <RefreshControl refreshing={room.isRefetching} onRefresh={reload} tintColor={colors.primary} />
      }>
      <Stack.Screen options={{ title: name }} />

      <Card>
        {openGathering ? (
          <>
            <Text style={{ color: colors.primary, fontWeight: '600' }}>모임 중</Text>
            <Text style={[styles.body, { fontSize: 18, fontWeight: '700' }]}>{openGathering.name}</Text>
            <Text style={styles.muted}>
              {formatDateTime(openGathering.startedAt)} 시작 · 사진 {openGathering.photoCount}장
            </Text>
            {/* Placeholder: the camera and album arrive in the photo phase. */}
            <Button title="카메라 (준비 중)" onPress={() => {}} disabled />
            <Button
              title="모임 끝내기"
              variant="secondary"
              onPress={() => confirmEnd(openGathering)}
              loading={end.isPending}
            />
          </>
        ) : (
          <>
            <Text style={[styles.body, { fontSize: 18, fontWeight: '700' }]}>오늘 모였나요?</Text>
            <Text style={styles.muted}>모임을 시작하면 방 친구들에게 알림이 가요.</Text>
            <Button title="모임 시작" onPress={() => start.mutate()} loading={start.isPending} />
          </>
        )}
      </Card>

      <SectionTitle>친구 초대</SectionTitle>
      <Card style={{ alignItems: 'center' }}>
        {invite.data ? (
          <>
            <View style={{ padding: spacing.md, backgroundColor: '#FFFFFF' }}>
              <QRCode value={invite.data.url} size={180} />
            </View>
            <Text style={styles.muted}>{formatDate(invite.data.expiresAt)}까지 쓸 수 있어요</Text>
            <Button
              title="링크 공유하기"
              onPress={() => shareLink(invite.data.url)}
              style={{ alignSelf: 'stretch' }}
            />
            <Button
              title="새 링크 만들기"
              variant="secondary"
              onPress={confirmNewInvite}
              loading={createInvite.isPending}
              style={{ alignSelf: 'stretch' }}
            />
          </>
        ) : invite.isError ? (
          <>
            <Text style={styles.message}>{errorMessage(invite.error)}</Text>
            <Button
              title="다시 시도"
              variant="secondary"
              onPress={() => void invite.refetch()}
              style={{ alignSelf: 'stretch' }}
            />
          </>
        ) : (
          <ActivityIndicator />
        )}
      </Card>

      <SectionTitle>{`멤버 ${memberCount}명 / 최대 ${maxMembers}명`}</SectionTitle>
      <Card>
        {members.map((member) => (
          <View key={member.userId} style={styles.row}>
            <Avatar nickname={member.nickname} color={member.profileColor} />
            <Text style={styles.body}>{member.nickname ?? '새 친구'}</Text>
          </View>
        ))}
      </Card>

      <SectionTitle>지난 모임</SectionTitle>
      <Card>
        {gatherings.isError ? (
          <Text style={styles.muted}>{errorMessage(gatherings.error)}</Text>
        ) : pastGatherings.length === 0 ? (
          <Text style={styles.muted}>아직 끝난 모임이 없어요.</Text>
        ) : (
          // Placeholder rows: each will open its album in the photo phase.
          pastGatherings.map((gathering) => (
            <View key={gathering.id} style={[styles.row, { justifyContent: 'space-between' }]}>
              <View style={{ flexShrink: 1 }}>
                <Text style={styles.body}>{gathering.name}</Text>
                <Text style={styles.muted}>{formatDate(gathering.startedAt)}</Text>
              </View>
              <Text style={styles.muted}>사진 {gathering.photoCount}장</Text>
            </View>
          ))
        )}
      </Card>

      <View style={{ gap: spacing.sm, marginTop: spacing.lg }}>
        <Button title="방 이름 바꾸기" variant="secondary" onPress={() => setRenaming(true)} />
        <Button title="방 나가기" variant="danger" onPress={confirmLeave} loading={leave.isPending} />
      </View>

      <TextPrompt
        visible={renaming}
        title="방 이름 바꾸기"
        placeholder="방 이름"
        initialValue={name}
        maxLength={ROOM_NAME_MAX_LENGTH}
        submitLabel="바꾸기"
        loading={rename.isPending}
        onSubmit={(value) => rename.mutate(value)}
        onClose={() => setRenaming(false)}
      />
    </ScrollView>
  );
}

function formatDate(iso: string): string {
  return new Date(iso).toLocaleDateString('ko-KR', { month: 'long', day: 'numeric' });
}

function formatDateTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    month: 'long',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
  });
}
