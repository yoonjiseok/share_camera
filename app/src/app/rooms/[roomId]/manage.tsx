import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import type { RoomDetail, RoomNotifications } from '../../../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../../../constants';
import { Alert } from '../../../ui/alert';
import {
  Button,
  ErrorState,
  Header,
  Loading,
  Row,
  Screen,
  SectionTitle,
  styles,
  SwitchRow,
  TextPrompt,
} from '../../../ui/components';
import { Icon } from '../../../ui/Icon';
import { colors, spacing, type } from '../../../ui/theme';

export default function RoomManageScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [renaming, setRenaming] = useState(false);

  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });

  const rename = useMutation({
    mutationFn: (name: string) => api.renameRoom(roomId, name),
    onSuccess: () => {
      setRenaming(false);
      void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    },
    onError: (error) => Alert.alert('이름을 바꾸지 못했어요', errorMessage(error)),
  });

  const notify = useMutation({
    mutationFn: (changes: Partial<RoomNotifications>) => api.updateRoomNotifications(roomId, changes),
    // Show the switch in its new position at once; put it back if the server refuses.
    onMutate: (changes) => {
      const previous = queryClient.getQueryData<RoomDetail>(['room', roomId]);
      if (previous) {
        queryClient.setQueryData<RoomDetail>(['room', roomId], {
          ...previous,
          notifications: { ...previous.notifications, ...changes },
        });
      }
      return { previous };
    },
    onError: (error, _changes, context) => {
      if (context?.previous) queryClient.setQueryData(['room', roomId], context.previous);
      Alert.alert('알림 설정을 바꾸지 못했어요', errorMessage(error));
    },
    onSuccess: (notifications) => {
      const current = queryClient.getQueryData<RoomDetail>(['room', roomId]);
      if (current) queryClient.setQueryData<RoomDetail>(['room', roomId], { ...current, notifications });
    },
  });

  const leave = useMutation({
    mutationFn: () => api.leaveRoom(roomId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      router.dismissTo('/');
    },
    onError: (error) => Alert.alert('방에서 나가지 못했어요', errorMessage(error)),
  });

  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, subscribed, notifications } = room.data;

  function confirmLeave() {
    Alert.alert('방에서 나갈까요?', '내가 올린 사진은 방에 그대로 남아요.', [
      { text: '취소', style: 'cancel' },
      { text: '나가기', style: 'destructive', onPress: () => leave.mutate() },
    ]);
  }

  return (
    <Screen>
      <Header title="방 설정" onBack={() => router.back()} />
      <ScrollView contentContainerStyle={{ padding: spacing.lg, gap: spacing.md }}>
        <View style={styles.list}>
          <Row label="방 이름 바꾸기" onPress={() => setRenaming(true)}>
            <Text style={[type.bodyMedium, { flex: 1 }]}>방 이름</Text>
            <Text numberOfLines={1} style={[type.caption, { flexShrink: 1 }]}>
              {name}
            </Text>
            <Icon name="chevron" size={20} color={colors.grey} />
          </Row>
          <Row last label="구독" onPress={() => router.push(`/paywall?roomId=${roomId}`)}>
            <Text style={[type.bodyMedium, { flex: 1 }]}>구독</Text>
            <Text style={type.caption}>{subscribed ? '구독 방' : '무료'}</Text>
            <Icon name="chevron" size={20} color={colors.grey} />
          </Row>
        </View>

        <SectionTitle>이 방의 알림</SectionTitle>
        <View style={styles.list}>
          <SwitchRow
            title="모임 시작"
            description="누군가 모임을 시작하면 알려요"
            value={notifications.gathering}
            onChange={(gathering) => notify.mutate({ gathering })}
          />
          <SwitchRow
            title="새 사진"
            description="친구가 올린 사진을 묶어서 알려요"
            value={notifications.newPhoto}
            onChange={(newPhoto) => notify.mutate({ newPhoto })}
          />
          <SwitchRow
            title="한도 임박"
            description="모임의 무료 장수 한도에 가까워지면 알려요"
            value={notifications.limit}
            onChange={(limit) => notify.mutate({ limit })}
          />
          {/* One switch for both deletion notices: locked photos, and a room that is no longer subscribed. */}
          <SwitchRow
            last
            title="사진 삭제 예정"
            description="잠긴 사진이나 방의 사진이 지워지기 전에 알려요"
            value={notifications.lockedExpiring}
            onChange={(lockedExpiring) => notify.mutate({ lockedExpiring })}
          />
        </View>

        <Button
          title="방 나가기"
          variant="danger"
          size="md"
          loading={leave.isPending}
          onPress={confirmLeave}
          style={{ marginTop: spacing.xl }}
        />
      </ScrollView>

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
    </Screen>
  );
}
