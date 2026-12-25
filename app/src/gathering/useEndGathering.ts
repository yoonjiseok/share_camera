import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Gathering } from '../api/types';
import { Alert } from '../ui/alert';

// "모임 끝내기", shared by the room, album and camera screens. After ending, offers
// to bring in photos taken with the phone's own camera during the gathering.
export function useEndGathering() {
  const router = useRouter();
  const queryClient = useQueryClient();

  const refresh = (gathering: Pick<Gathering, 'id' | 'roomId'>) => {
    void queryClient.invalidateQueries({ queryKey: ['room', gathering.roomId] });
    void queryClient.invalidateQueries({ queryKey: ['gatherings', gathering.roomId] });
    void queryClient.invalidateQueries({ queryKey: ['gathering', gathering.id] });
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
  };

  const end = useMutation({
    mutationFn: (gathering: Pick<Gathering, 'id' | 'roomId'>) => api.endGathering(gathering.id),
    onSuccess: (ended) => {
      refresh(ended);
      router.dismissTo(`/rooms/${ended.roomId}`);
      router.push(`/gatherings/${ended.id}/import`);
    },
    onError: (error, gathering) => {
      // Probably ended by someone else or automatically: show the current state.
      refresh(gathering);
      Alert.alert('모임을 끝내지 못했어요', errorMessage(error));
    },
  });

  function confirmEnd(gathering: Pick<Gathering, 'id' | 'roomId'>) {
    Alert.alert('모임을 끝낼까요?', '끝낸 뒤에는 이 모임에 이어서 찍을 수 없어요.', [
      { text: '취소', style: 'cancel' },
      { text: '모임 끝내기', onPress: () => end.mutate(gathering) },
    ]);
  }

  return { confirmEnd, ending: end.isPending };
}
