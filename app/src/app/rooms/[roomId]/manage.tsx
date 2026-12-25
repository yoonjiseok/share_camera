import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import type { RoomDetail, RoomNotifications } from '../../../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../../../constants';
import { NOTIFICATION_SWITCHES } from '../../../push/switches';
import { Alert } from '../../../ui/alert';
import {
  Button,
  Chevron,
  ErrorState,
  Header,
  Loading,
  Row,
  Screen,
  Section,
  SectionTitle,
  SwitchRow,
  TextPrompt,
} from '../../../ui/components';
import { GUTTER, spacing, type } from '../../../ui/theme';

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
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.huge }}>
        <Section>
          <Row label="방 이름 바꾸기" onPress={() => setRenaming(true)}>
            <Text style={[type.body, { flex: 1 }]}>방 이름</Text>
            <Text numberOfLines={1} style={[type.caption, { flexShrink: 1 }]}>
              {name}
            </Text>
            <Chevron />
          </Row>
          <Row last label="구독" onPress={() => router.push(`/paywall?roomId=${roomId}`)}>
            <Text style={[type.body, { flex: 1 }]}>구독</Text>
            <Text style={type.caption}>{subscribed ? '구독 방' : '무료'}</Text>
            <Chevron />
          </Row>
        </Section>

        <SectionTitle>이 방의 알림</SectionTitle>
        <Section>
          {NOTIFICATION_SWITCHES.map(({ key, title, description }, index) => (
            <SwitchRow
              key={key}
              last={index === NOTIFICATION_SWITCHES.length - 1}
              title={title}
              description={description}
              value={notifications[key]}
              onChange={(value) => notify.mutate({ [key]: value })}
            />
          ))}
        </Section>

        <View style={{ alignItems: 'flex-start', paddingHorizontal: GUTTER - spacing.md, marginTop: spacing.xxxl }}>
          <Button title="방 나가기" variant="danger" size="md" loading={leave.isPending} onPress={confirmLeave} />
        </View>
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
