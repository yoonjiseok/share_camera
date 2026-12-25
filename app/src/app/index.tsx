import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { FlatList, Pressable, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Room } from '../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../constants';
import { Alert } from '../ui/alert';
import { Button, EmptyState, ErrorState, IconButton, Loading, Screen, TextPrompt } from '../ui/components';
import { formatShortDate } from '../ui/format';
import { Icon } from '../ui/Icon';
import { COVER_PHOTO_COUNT, CoverRow } from '../ui/PhotoThumb';
import { colors, font, radius, spacing, type } from '../ui/theme';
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
          paddingHorizontal: spacing.xl,
          paddingTop: spacing.xxl,
          paddingBottom: spacing.md,
          flexDirection: 'row',
          alignItems: 'center',
          gap: spacing.sm,
        }}>
        <Text accessibilityRole="header" style={[type.title, { flex: 1 }]}>
          모임방
        </Text>
        <IconButton name="settings" label="설정" background={colors.surface} onPress={() => router.push('/settings')} />
        <IconButton name="plus" label="새 방 만들기" background={colors.surface} onPress={() => setCreating(true)} />
      </View>

      {rooms.isPending ? (
        <Loading />
      ) : rooms.isError ? (
        <ErrorState message={errorMessage(rooms.error)} onRetry={() => void rooms.refetch()} />
      ) : (
        <FlatList
          data={rooms.data.rooms}
          keyExtractor={(room) => room.id}
          contentContainerStyle={{ paddingHorizontal: spacing.lg, gap: spacing.md, flexGrow: 1 }}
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
              <Text style={[type.caption, { margin: spacing.xs }]}>
                방에 들어가 있으면 모임에서 찍은 사진이 원본 그대로 자동으로 모여요.
              </Text>
            ) : undefined
          }
          renderItem={({ item }) => <RoomCard room={item} onPress={() => router.push(`/rooms/${item.id}`)} />}
        />
      )}

      <View style={{ paddingHorizontal: spacing.lg, paddingTop: spacing.md, paddingBottom: spacing.lg, gap: spacing.sm }}>
        <Button title="QR 찍고 들어가기" icon="scan" onPress={() => router.push('/scan')} />
        <Button title="새 방 만들기" variant="surface" size="md" onPress={() => setCreating(true)} />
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

function RoomCard({ room, onPress }: { room: Room; onPress: () => void }) {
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
  if (list.length > 0) details.push(`모임 ${list.length}번`);
  if (latest) details.push(`최근 ${formatShortDate(latest.startedAt)} ${latest.name}`);

  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${room.name}, ${details.join(', ')}${live ? ', 모임 중' : ''}`}
      onPress={onPress}
      style={({ pressed }) => ({
        backgroundColor: colors.surface,
        borderRadius: radius.card,
        padding: 14,
        gap: spacing.md,
        opacity: pressed ? 0.7 : 1,
      })}>
      <CoverRow photos={photos} total={total} />
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.md }}>
        <View style={{ flex: 1, minWidth: 0 }}>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
            <Text numberOfLines={1} style={[type.cardTitle, { flexShrink: 1 }]}>
              {room.name}
            </Text>
            {live && (
              <View
                style={{
                  flexDirection: 'row',
                  alignItems: 'center',
                  gap: 5,
                  backgroundColor: colors.accentTint,
                  borderRadius: 10,
                  paddingHorizontal: 8,
                  paddingVertical: 2,
                }}>
                <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: colors.accent }} />
                <Text style={{ fontFamily: font.bold, fontSize: 12, color: colors.accentInk }}>모임 중</Text>
              </View>
            )}
          </View>
          <Text numberOfLines={1} style={type.caption}>
            {details.join(' · ')}
          </Text>
        </View>
        <Icon name="chevron" size={20} color={colors.grey} />
      </View>
    </Pressable>
  );
}
