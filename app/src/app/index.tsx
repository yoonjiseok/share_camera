import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { FlatList, Pressable, StyleSheet, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Room } from '../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../constants';
import { gatheringCaption } from '../gathering/label';
import { Alert } from '../ui/alert';
import { Button, EmptyState, ErrorState, IconButton, LiveMark, Loading, Screen, TextPrompt } from '../ui/components';
import { COVER_PHOTO_COUNT, CoverMosaic } from '../ui/PhotoThumb';
import { colors, GUTTER, HAIRLINE, spacing, type } from '../ui/theme';
import { useRefetchOnFocus } from '../ui/useRefetchOnFocus';

export default function RoomListScreen() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [creating, setCreating] = useState(false);

  const rooms = useQuery({ queryKey: ['rooms'], queryFn: api.listRooms });
  useRefetchOnFocus(() => {
    void rooms.refetch();
    void queryClient.invalidateQueries({ queryKey: ['gatherings'] });
  });

  const createRoom = useMutation({
    mutationFn: api.createRoom,
    onSuccess: (room) => {
      setCreating(false);
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      // A new room starts with inviting friends.
      router.push(`/rooms/${room.id}`);
      router.push(`/rooms/${room.id}/invite`);
    },
    onError: (error) => Alert.alert('방을 만들지 못했어요', errorMessage(error)),
  });

  return (
    <Screen>
      <View
        style={{
          paddingLeft: GUTTER,
          paddingRight: spacing.sm,
          paddingTop: spacing.lg,
          paddingBottom: spacing.md,
          flexDirection: 'row',
          alignItems: 'center',
        }}>
        <Text accessibilityRole="header" style={[type.title, { flex: 1 }]}>
          모임방
        </Text>
        <IconButton name="settings" label="설정" onPress={() => router.push('/settings')} />
        <IconButton name="plus" label="새 방 만들기" onPress={() => setCreating(true)} />
      </View>

      {rooms.isPending ? (
        <Loading />
      ) : rooms.isError ? (
        <ErrorState message={errorMessage(rooms.error)} onRetry={() => void rooms.refetch()} />
      ) : (
        <FlatList
          data={rooms.data.rooms}
          keyExtractor={(room) => room.id}
          contentContainerStyle={{ gap: spacing.xxxl, paddingBottom: spacing.xxl, flexGrow: 1 }}
          refreshing={rooms.isRefetching}
          onRefresh={() => void rooms.refetch()}
          ListEmptyComponent={
            <EmptyState
              title="아직 모임방이 없어요"
              message={'방을 만들어 친구를 초대하거나,\n친구의 초대 QR을 찍어 들어가 보세요.'}
            />
          }
          ListFooterComponent={
            rooms.data.rooms.length > 0 ? (
              <Text style={[type.small, { paddingHorizontal: GUTTER, maxWidth: 290 }]}>
                방에 들어가 있으면 모임에서 찍은 사진이 원본 그대로 자동으로 모여요.
              </Text>
            ) : undefined
          }
          renderItem={({ item }) => <RoomEntry room={item} onPress={() => router.push(`/rooms/${item.id}`)} />}
        />
      )}

      <View style={styles.footer}>
        <Button title="새 방 만들기" variant="outline" size="md" style={{ flex: 1 }} onPress={() => setCreating(true)} />
        <Button title="QR 찍고 들어가기" icon="scan" size="md" style={{ flex: 1.3 }} onPress={() => router.push('/scan')} />
      </View>

      <TextPrompt
        visible={creating}
        title="새 방 만들기"
        message="자주 모이는 친구들의 이름을 붙여 보세요."
        placeholder="방 이름"
        maxLength={ROOM_NAME_MAX_LENGTH}
        submitLabel="만들기"
        loading={createRoom.isPending}
        onSubmit={(name) => createRoom.mutate(name)}
        onClose={() => setCreating(false)}
      />
    </Screen>
  );
}

function RoomEntry({ room, onPress }: { room: Room; onPress: () => void }) {
  const gatherings = useQuery({
    queryKey: ['gatherings', room.id],
    queryFn: () => api.listGatherings(room.id),
  });
  const list = gatherings.data?.gatherings ?? [];
  const latest = list.reduce<(typeof list)[number] | null>(
    (best, gathering) => (!best || gathering.startedAt > best.startedAt ? gathering : best),
    null,
  );
  const cover = useQuery({
    queryKey: ['photos', latest?.id, 'cover'],
    queryFn: () => api.listPhotos(latest?.id as string, { limit: COVER_PHOTO_COUNT }),
    enabled: latest !== null && latest.photoCount > 0,
  });
  const photos = cover.data?.photos ?? [];
  const total = latest?.photoCount ?? 0;
  const live = room.openGatheringId !== null;

  const details = [`${room.memberCount}명`];
  if (latest) details.push(`최근 ${latest.name}`);
  // Which gathering of the room the latest one is, and when: "3번째 모임 · 12월 1일 (화)".
  const latestLabel = latest ? gatheringCaption(latest) : null;

  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${room.name}, ${details.join(', ')}${latestLabel ? `, ${latestLabel}` : ''}${live ? ', 모임 중' : ''}`}
      onPress={onPress}
      style={({ pressed }) => ({ gap: spacing.md, opacity: pressed ? 0.7 : 1 })}>
      {/* The room's latest photos lead; a room without photos is its name alone, under a hairline. */}
      {total > 0 ? <CoverMosaic photos={photos} total={total} /> : <View style={styles.rule} />}
      <View style={{ paddingHorizontal: GUTTER, gap: 2 }}>
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
          <Text numberOfLines={1} style={[type.heading, { flexShrink: 1 }]}>
            {room.name}
          </Text>
          {live && <LiveMark />}
        </View>
        <Text numberOfLines={1} style={type.caption}>
          {details.join(' · ')}
        </Text>
        {latestLabel && (
          <Text numberOfLines={1} style={type.caption}>
            {latestLabel}
          </Text>
        )}
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  footer: {
    paddingHorizontal: GUTTER,
    paddingTop: spacing.md,
    paddingBottom: spacing.lg,
    flexDirection: 'row',
    gap: spacing.sm,
    borderTopWidth: HAIRLINE,
    borderTopColor: colors.line,
  },
  rule: { height: HAIRLINE, backgroundColor: colors.line, marginHorizontal: GUTTER, marginBottom: spacing.xs },
});
