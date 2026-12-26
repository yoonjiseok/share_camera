import { useMutation, useQueryClient } from '@tanstack/react-query';

import { api } from '../api';
import { errorMessage, isRoomClosed } from '../api/errors';
import { Alert } from '../ui/alert';

// "새 링크 만들기", asked for confirmation first.
export function useNewInvite(roomId: string) {
  const queryClient = useQueryClient();
  const create = useMutation({
    mutationFn: () => api.createInvite(roomId),
    onSuccess: (created) => {
      queryClient.setQueryData(['invite', roomId], created);
      // The room no longer suggests a new link after a kick.
      void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
    },
    onError: (error) => {
      if (!isRoomClosed(error)) Alert.alert('초대 링크를 만들지 못했어요', errorMessage(error));
    },
  });

  function confirmNewInvite() {
    Alert.alert('새 링크를 만들까요?', '이전에 보낸 링크와 QR은 더 이상 쓸 수 없어요.', [
      { text: '취소', style: 'cancel' },
      { text: '새 링크 만들기', onPress: () => create.mutate() },
    ]);
  }

  return { confirmNewInvite, creating: create.isPending };
}
