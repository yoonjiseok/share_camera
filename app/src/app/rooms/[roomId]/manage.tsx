import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage, isRoomClosed, isRoomDeleted } from '../../../api/errors';
import { ROOM_NAME_MAX_LENGTH } from '../../../constants';
import { PLAN_NAMES } from '../../../plan/wording';
import { RoomClosed } from '../../../room/RoomClosed';
import { Alert } from '../../../ui/alert';
import {
  Button,
  Chevron,
  Divider,
  ErrorState,
  Header,
  Loading,
  Row,
  Screen,
  Section,
  TextPrompt,
} from '../../../ui/components';
import { GUTTER, spacing, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';

export default function RoomManageScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const back = useBack(`/rooms/${roomId}`);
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
    onError: (error) => {
      if (!isRoomClosed(error)) Alert.alert('이름을 바꾸지 못했어요', errorMessage(error));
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

  if (isRoomClosed(room.error)) return <RoomClosed roomId={roomId} deleted={isRoomDeleted(room.error)} />;
  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, plan, createdByMe, subscription, memberCount } = room.data;

  // An event room is renamed by its creator only.
  const mayRename = plan !== 'prepaid' || createdByMe;

  function confirmLeave() {
    const paying = subscription?.paidByMe && !subscription.cancelRequestedAt;
    const note = paying ? ' 구독 결제는 방에 남아요. 해지는 설정에서 할 수 있어요.' : '';
    Alert.alert('방에서 나갈까요?', `내가 올린 사진은 방에 그대로 남아요.${note}`, [
      { text: '취소', style: 'cancel' },
      { text: '나가기', style: 'destructive', onPress: () => leave.mutate() },
    ]);
  }

  return (
    <Screen>
      <Header title="방 설정" onBack={back} />
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.huge }}>
        <Section>
          <Row label="방 이름 바꾸기" onPress={mayRename ? () => setRenaming(true) : undefined}>
            <Text style={[type.body, { flex: 1 }]}>방 이름</Text>
            <Text numberOfLines={1} style={[type.caption, { flexShrink: 1 }]}>
              {name}
            </Text>
            {mayRename && <Chevron />}
          </Row>
          <Row
            label={createdByMe && plan === 'free' ? '방 종류 바꾸기' : '방 종류'}
            onPress={() => router.push(`/rooms/${roomId}/plan`)}>
            <Text style={[type.body, { flex: 1 }]}>{createdByMe && plan === 'free' ? '방 종류 바꾸기' : '방 종류'}</Text>
            <Text style={type.caption}>{PLAN_NAMES[plan]}</Text>
            <Chevron />
          </Row>
          <Row last label={`참여자 ${memberCount}명`} onPress={() => router.push(`/rooms/${roomId}/members`)}>
            <Text style={[type.body, { flex: 1 }]}>{createdByMe ? '참여자 관리' : '참여자'}</Text>
            <Text style={type.caption}>{memberCount}명</Text>
            <Chevron />
          </Row>
        </Section>

        <View style={{ alignItems: 'flex-start', paddingHorizontal: GUTTER - spacing.md, marginTop: spacing.xxxl }}>
          <Button title="방 나가기" variant="danger" size="md" loading={leave.isPending} onPress={confirmLeave} />
        </View>

        {createdByMe && (
          <View style={{ marginTop: spacing.huge }}>
            <Divider />
            <View style={{ alignItems: 'flex-start', paddingHorizontal: GUTTER - spacing.md, paddingTop: spacing.md }}>
              <Button title="방 지우기" variant="danger" size="md" onPress={() => router.push(`/rooms/${roomId}/delete`)} />
            </View>
          </View>
        )}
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
