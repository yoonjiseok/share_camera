import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useCallback, useState } from 'react';
import { ScrollView, StyleSheet, Text, View } from 'react-native';

import { AlbumView } from '../../../album/AlbumView';
import { limitSummary } from '../../../album/limit';
import { api } from '../../../api';
import { ApiError, errorMessage, isRoomClosed, isRoomDeleted } from '../../../api/errors';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { StartGathering } from '../../../gathering/StartGathering';
import { dailyStartUsed } from '../../../gathering/startState';
import { InviteTab } from '../../../room/InviteTab';
import { PastGatherings } from '../../../room/PastGatherings';
import { RoomClosed } from '../../../room/RoomClosed';
import { PlanNotice, RoomWarnings } from '../../../room/RoomNotices';
import { parseRoomTab, roomAlbumId } from '../../../room/roomScreen';
import { RoomTabs } from '../../../room/RoomTabs';
import { Alert } from '../../../ui/alert';
import { ErrorState, Header, IconButton, Loading, Screen, Section } from '../../../ui/components';
import { colors, spacing, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';
import { useRefetchOnFocus } from '../../../ui/useRefetchOnFocus';
import { UploadNotice } from '../../../upload/UploadNotice';

export default function RoomScreen() {
  const params = useLocalSearchParams<{ roomId: string; tab?: string }>();
  const { roomId } = params;
  const tab = parseRoomTab(params.tab);
  const router = useRouter();
  const back = useBack('/');
  const queryClient = useQueryClient();
  // The gathering being looked at or selected from: it stays on screen if it ends meanwhile.
  const [held, setHeld] = useState<string | null>(null);
  // Set when something inside a tab found out first that the room refuses us.
  const [refused, setRefused] = useState<{ deleted: boolean } | null>(null);
  const onClosed = useCallback((deleted: boolean) => setRefused({ deleted }), []);

  // No websockets: a gathering a friend starts or ends, and friends joining, show up by
  // reloading while the screen is in view (not while the browser tab is hidden).
  const focused = useIsFocused();
  // A room that refuses us is not asked again.
  const refetchInterval = (query: { state: { error: unknown } }) =>
    focused && !isRoomClosed(query.state.error) ? OPEN_GATHERING_POLL_MS : false;
  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId), refetchInterval });
  const gatherings = useQuery({
    queryKey: ['gatherings', roomId],
    queryFn: () => api.listGatherings(roomId),
    refetchInterval,
  });
  const albumId = held ?? (room.data ? roomAlbumId(room.data) : null);
  const detail = useQuery({
    queryKey: ['gathering', albumId],
    queryFn: () => api.getGathering(albumId as string),
    enabled: albumId !== null,
    refetchInterval,
  });

  const reload = () => {
    void room.refetch();
    void gatherings.refetch();
    if (albumId) void detail.refetch();
  };
  useRefetchOnFocus(reload);

  const refreshAll = () => {
    void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['gatherings', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
  };

  // The photos appear on this screen once the room is reloaded.
  const start = useMutation({
    mutationFn: () => api.startGathering(roomId),
    onSuccess: refreshAll,
    onError: (error) => {
      if (isRoomClosed(error)) return;
      // Someone else started one first; show it.
      // Or today's start of a free room was used meanwhile.
      const stale = ['GATHERING_ALREADY_OPEN', 'FREE_ROOM_DAILY_LIMIT'];
      if (error instanceof ApiError && stale.includes(error.code)) refreshAll();
      Alert.alert('모임을 시작하지 못했어요', errorMessage(error));
    },
  });

  const errors = [room.error, gatherings.error, detail.error];
  if (refused || errors.some(isRoomClosed)) {
    return <RoomClosed roomId={roomId} deleted={refused?.deleted || errors.some(isRoomDeleted)} />;
  }
  if (!room.data) {
    if (!room.isError) return <Loading />;
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, memberCount, openGathering, plan, prepaid } = room.data;
  const summary = detail.data ? limitSummary(detail.data) : null;
  const openSummary = openGathering && detail.data?.id === openGathering.id ? summary : null;
  const kind = plan === 'subscription' ? ' · 구독 방' : plan === 'prepaid' ? ' · 행사 방' : '';

  return (
    <Screen>
      <Header
        title={name}
        subtitle={`${memberCount}명 들어옴${kind}`}
        onBack={back}
        right={<IconButton name="settings" label="방 설정" onPress={() => router.push(`/rooms/${roomId}/manage`)} />}
      />
      <RoomTabs
        tab={tab}
        photoCount={albumId === null ? undefined : (summary?.used ?? openGathering?.photoCount)}
        onChange={(next) => router.setParams({ tab: next })}
      />

      {tab === 'qr' ? (
        <InviteTab room={room.data} updatedAt={room.dataUpdatedAt} onClosed={onClosed} />
      ) : albumId !== null ? (
        <AlbumView
          key={albumId}
          gatheringId={albumId}
          inRoom={{
            onHold: setHeld,
            onClosed,
            // An event room's notices are its album header.
            top: prepaid ? null : (
              <>
                <RoomWarnings room={room.data} open={openSummary} />
                <PastGatherings gatherings={gatherings} compact />
              </>
            ),
            bottom: prepaid ? null : (
              <View style={{ marginTop: spacing.xxl }}>
                <PlanNotice room={room.data} />
              </View>
            ),
          }}
        />
      ) : (
        <ScrollView contentContainerStyle={{ paddingBottom: spacing.huge }}>
          <Section style={styles.start}>
            <View style={{ gap: spacing.xs }}>
              <Text style={type.display}>오늘 모였나요?</Text>
              <Text style={[type.body, { color: colors.grey }]}>모임을 시작하고 방 링크를 친구들에게 보내 주세요.</Text>
            </View>
            <StartGathering
              usedToday={dailyStartUsed(room.data)}
              starting={start.isPending}
              onStart={() => start.mutate()}
            />
          </Section>
          <UploadNotice />
          <RoomWarnings room={room.data} open={null} />
          <PlanNotice room={room.data} />
          <PastGatherings gatherings={gatherings} />
        </ScrollView>
      )}
    </Screen>
  );
}

const styles = StyleSheet.create({
  start: { paddingTop: spacing.xl, paddingBottom: spacing.xxxl, gap: spacing.xxl },
});
