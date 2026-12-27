import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { ScrollView, Text, TextInput, View } from 'react-native';

import { api } from '../../../api';
import { ApiError, errorMessage, isRoomClosed, isRoomDeleted, serverMessage } from '../../../api/errors';
import type { Gathering, Room } from '../../../api/types';
import { ROOM_NAME_MAX_LENGTH } from '../../../constants';
import { useCancelSubscription } from '../../../plan/useCancelSubscription';
import { deletionView, nameMatches, roomPhotoTotal } from '../../../room/deletion';
import { RoomClosed } from '../../../room/RoomClosed';
import { Alert } from '../../../ui/alert';
import { Button, EmptyState, ErrorState, Header, Loading, Screen, styles } from '../../../ui/components';
import { colors, GUTTER, spacing, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';
import { uploadQueue, videoUploader } from '../../../upload';
import { rapidShoot } from '../../../upload/rapidShoot';

// "방 지우기", confirmed by typing the room's name. A screen of its own, so that the field
// stays above the phone's keyboard.
export default function DeleteRoomScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const back = useBack(`/rooms/${roomId}/manage`);
  const queryClient = useQueryClient();
  const { confirmCancel, cancelling } = useCancelSubscription();
  const [typed, setTyped] = useState('');

  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });
  const gatherings = useQuery({ queryKey: ['gatherings', roomId], queryFn: () => api.listGatherings(roomId) });

  // The room's cached queries are removed once this screen is gone: removed under a screen
  // that still shows them, they would be asked for again.
  const mounted = useRef(true);
  const forget = useRef<(() => void) | null>(null);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      forget.current?.();
    };
  }, []);

  const remove = useMutation({
    mutationFn: async () => {
      // Asked before deleting: afterwards the room no longer says which gatherings it had.
      const list = await api
        .listGatherings(roomId)
        .catch(() => queryClient.getQueryData<{ gatherings: Gathering[] }>(['gatherings', roomId]));
      try {
        await api.deleteRoom(roomId);
      } catch (error) {
        // Deleted by an earlier try whose answer was lost.
        if (!isRoomDeleted(error)) throw error;
      }
      const ids = [
        ...(list?.gatherings ?? []).map((gathering) => gathering.id),
        room.data?.openGathering?.id,
        room.data?.prepaid?.eventGatheringId,
      ];
      return new Set(ids.filter((value) => value !== undefined));
    },
    onSuccess: (gatheringIds) => {
      // Waiting uploads would only be refused.
      void uploadQueue.dropGatherings(gatheringIds).catch(() => {});
      void videoUploader.dropGatherings(gatheringIds).catch(() => {});
      const shooting = rapidShoot.getSnapshot();
      if (shooting && gatheringIds.has(shooting.gatheringId)) rapidShoot.dismiss();

      queryClient.setQueryData<{ rooms: Room[] }>(['rooms'], (data) =>
        data ? { rooms: data.rooms.filter((other) => other.id !== roomId) } : data,
      );
      for (const key of ['rooms', 'payments', 'mySubscriptions']) {
        void queryClient.invalidateQueries({ queryKey: [key] });
      }
      const own = new Set([roomId, ...gatheringIds]);
      forget.current = () =>
        queryClient.removeQueries({ predicate: (query) => own.has(query.queryKey[1] as string) });
      if (!mounted.current) forget.current();

      router.dismissTo('/');
      // The browser's alert holds the page: said once the home screen is drawn.
      setTimeout(() => Alert.alert('방을 지웠어요'), 100);
    },
    onError: (error) => {
      // A subscription started meanwhile: show the room as it is now.
      if (error instanceof ApiError && error.code === 'SUBSCRIPTION_ACTIVE') void room.refetch();
    },
  });

  // Ahead of the errors below: the one deleting is not told that somebody deleted the room.
  if (remove.isPending || remove.isSuccess) return <Loading />;
  if (isRoomClosed(room.error)) return <RoomClosed roomId={roomId} deleted={isRoomDeleted(room.error)} />;
  if (room.isPending || gatherings.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, createdByMe, subscription } = room.data;
  const view = deletionView(room.data, roomPhotoTotal(gatherings.data?.gatherings, room.data));
  const matches = nameMatches(typed, name);

  if (!createdByMe) {
    return (
      <Screen>
        <Header onBack={back} />
        <EmptyState title="방 만든 사람만 지울 수 있어요" />
      </Screen>
    );
  }

  return (
    <Screen>
      <Header onBack={back} backIcon="close" />
      <ScrollView
        keyboardShouldPersistTaps="handled"
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingBottom: spacing.huge, gap: spacing.xl }}>
        <Text accessibilityRole="header" style={type.title}>
          방을 지울까요?
        </Text>

        {view.kind === 'subscribed' ? (
          <>
            <Text style={type.body}>
              {view.cancelled
                ? '해지한 구독의 기간이 아직 남아 있어요. 기간이 끝난 뒤에 지울 수 있어요'
                : '구독 중인 방은 지울 수 없어요. 구독을 먼저 해지해 주세요'}
            </Text>
            {!view.cancelled && subscription?.paidByMe && (
              <Button
                title="구독 해지"
                variant="outline"
                size="md"
                loading={cancelling}
                onPress={() => confirmCancel(roomId, subscription.currentPeriodEnd)}
              />
            )}
          </>
        ) : (
          <>
            <View style={{ gap: spacing.xs }}>
              {view.lines.map((line) => (
                <Text key={line} style={type.body}>
                  {line}
                </Text>
              ))}
            </View>
            {view.refundHint && (
              <View style={{ gap: spacing.sm, alignItems: 'flex-start' }}>
                <Text style={type.bodyMedium}>환불을 받으려면 먼저 환불해 주세요</Text>
                <Button title="결제 내역" variant="outline" size="sm" onPress={() => router.push('/payments')} />
              </View>
            )}
            <View style={{ gap: spacing.xs }}>
              <Text style={type.caption}>지우려면 방 이름 ‘{name}’을(를) 그대로 입력해 주세요</Text>
              <TextInput
                accessibilityLabel="방 이름 입력"
                value={typed}
                onChangeText={setTyped}
                placeholder={name}
                placeholderTextColor={colors.placeholder}
                maxLength={ROOM_NAME_MAX_LENGTH + 10}
                autoCorrect={false}
                autoCapitalize="none"
                style={styles.input}
              />
            </View>
            {remove.isError && (
              <Text accessibilityLiveRegion="polite" style={[type.caption, { color: colors.danger }]}>
                {serverMessage(remove.error)}
              </Text>
            )}
            <Button title="방 지우기" variant="danger" disabled={!matches} onPress={() => remove.mutate()} />
          </>
        )}
      </ScrollView>
    </Screen>
  );
}
