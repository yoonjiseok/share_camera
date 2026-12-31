import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useEffect } from 'react';
import { View } from 'react-native';

import type { Gathering } from '../api/types';
import { Button, EmptyState, Screen } from '../ui/components';
import { spacing } from '../ui/theme';
import { uploadQueue } from '../upload';
import { UploadNotice } from '../upload/UploadNotice';
import { dropFromRoomList, removeRoomQueries } from './forgetRoom';

// Shown by every screen of a room the server refuses: the participant was kicked (or left),
// or the room's creator deleted it. The room leaves the list and the caches.
export function RoomClosed({
  roomId,
  gatheringId,
  deleted,
}: {
  roomId?: string;
  gatheringId?: string;
  deleted?: boolean;
}) {
  const router = useRouter();
  const queryClient = useQueryClient();

  useEffect(() => {
    dropFromRoomList(queryClient, roomId);
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    // Waiting uploads are tried now, refused, and stop.
    void uploadQueue.wake();
    // When the screen is left: nothing of the room stays cached.
    return () => {
      const list = queryClient.getQueryData<{ gatherings: Gathering[] }>(['gatherings', roomId]);
      const own = new Set([roomId, gatheringId, ...(list?.gatherings ?? []).map((item) => item.id)]);
      removeRoomQueries(queryClient, own);
    };
  }, [queryClient, roomId, gatheringId]);

  return (
    <Screen>
      <View style={{ paddingTop: spacing.lg }}>
        {/* Photos just taken that were refused are offered for saving here. */}
        <UploadNotice />
      </View>
      <EmptyState
        title={deleted ? '방 만든 사람이 지운 방이에요' : '이 방에서 나오게 됐어요'}
        message={deleted ? undefined : '이 방의 사진은 더 이상 볼 수 없어요.'}>
        <Button title="처음으로" variant="outline" size="md" style={{ marginTop: spacing.xl }} onPress={() => router.dismissTo('/')} />
      </EmptyState>
    </Screen>
  );
}
