import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Stack, useRouter } from 'expo-router';
import { useState } from 'react';
import { FlatList, Pressable, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import { ROOM_NAME_MAX_LENGTH } from '../constants';
import { Alert } from '../ui/alert';
import { Button, Card, ErrorState, Loading, styles, TextPrompt } from '../ui/components';
import { colors, spacing } from '../ui/theme';
import { useRefetchOnFocus } from '../ui/useRefetchOnFocus';

export default function RoomListScreen() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [creating, setCreating] = useState(false);

  const rooms = useQuery({ queryKey: ['rooms'], queryFn: api.listRooms });
  useRefetchOnFocus(rooms.refetch);

  const createRoom = useMutation({
    mutationFn: api.createRoom,
    onSuccess: (room) => {
      setCreating(false);
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      router.push(`/rooms/${room.id}`);
    },
    onError: (error) => Alert.alert('방을 만들지 못했어요', errorMessage(error)),
  });

  return (
    <View style={styles.screen}>
      <Stack.Screen
        options={{
          headerRight: () => (
            <Pressable accessibilityRole="button" hitSlop={12} onPress={() => router.push('/settings')}>
              <Text style={{ color: colors.text, fontSize: 16 }}>설정</Text>
            </Pressable>
          ),
        }}
      />
      {rooms.isPending ? (
        <Loading />
      ) : rooms.isError ? (
        <ErrorState message={errorMessage(rooms.error)} onRetry={() => void rooms.refetch()} />
      ) : (
        <FlatList
          data={rooms.data.rooms}
          keyExtractor={(room) => room.id}
          contentContainerStyle={[styles.content, { flexGrow: 1 }]}
          refreshing={rooms.isRefetching}
          onRefresh={() => void rooms.refetch()}
          ListEmptyComponent={
            <View style={{ flex: 1, justifyContent: 'center', gap: spacing.sm }}>
              <Text style={[styles.title, { textAlign: 'center' }]}>아직 방이 없어요</Text>
              <Text style={styles.message}>
                방을 만들고 친구를 초대하거나,{'\n'}친구가 보낸 초대 링크를 눌러 들어가세요.
              </Text>
            </View>
          }
          renderItem={({ item }) => (
            <Pressable accessibilityRole="button" onPress={() => router.push(`/rooms/${item.id}`)}>
              <Card>
                <View style={[styles.row, { justifyContent: 'space-between' }]}>
                  <Text style={[styles.body, { fontWeight: '700', fontSize: 18, flexShrink: 1 }]}>
                    {item.name}
                  </Text>
                  {item.openGatheringId && (
                    <Text style={{ color: colors.primary, fontWeight: '600' }}>모임 중</Text>
                  )}
                </View>
                <Text style={styles.muted}>
                  {item.memberCount}명 / 최대 {item.maxMembers}명
                </Text>
              </Card>
            </Pressable>
          )}
        />
      )}
      <View style={{ padding: spacing.md }}>
        <Button title="방 만들기" onPress={() => setCreating(true)} />
      </View>
      <TextPrompt
        visible={creating}
        title="방 만들기"
        placeholder="방 이름"
        maxLength={ROOM_NAME_MAX_LENGTH}
        submitLabel="만들기"
        loading={createRoom.isPending}
        onSubmit={(name) => createRoom.mutate(name)}
        onClose={() => setCreating(false)}
      />
    </View>
  );
}
