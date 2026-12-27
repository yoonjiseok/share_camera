import { useMutation, useQueryClient } from '@tanstack/react-query';

import { api } from '../api';
import { serverMessage } from '../api/errors';
import { Alert } from '../ui/alert';
import { momentOf } from './dates';
import { usePlans } from './usePlans';

// "구독 해지", for the person who pays. It stays in force until the period ends.
export function useCancelSubscription() {
  const queryClient = useQueryClient();
  const graceDays = usePlans().data?.subscription.graceDays;
  const cancel = useMutation({
    mutationFn: api.cancelSubscription,
    onSuccess: (_, roomId) => {
      void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
      void queryClient.invalidateQueries({ queryKey: ['mySubscriptions'] });
    },
    onError: (error) => Alert.alert('해지하지 못했어요', serverMessage(error)),
  });

  function confirmCancel(roomId: string, periodEnd: string) {
    const grace = graceDays ? ` 지금까지 모은 사진은 그 뒤 ${graceDays}일 동안 내려받을 수 있어요.` : '';
    Alert.alert(
      '구독을 해지할까요?',
      `${momentOf(periodEnd)}까지는 지금처럼 쓸 수 있어요. 그 뒤에는 무료 방이 되고 새 사진에 한도가 걸려요.${grace} 해지는 되돌릴 수 없어요.`,
      [
        { text: '닫기', style: 'cancel' },
        { text: '구독 해지', style: 'destructive', onPress: () => cancel.mutate(roomId) },
      ],
    );
  }

  return { confirmCancel, cancelling: cancel.isPending };
}
