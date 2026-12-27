import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { ScrollView, StyleSheet, Text, View } from 'react-native';

import { api, devPlans } from '../api';
import { errorMessage, serverMessage } from '../api/errors';
import type { Payment } from '../api/types';
import { isDeletedRoom, paymentLine, paymentStatus, paymentTitle, refundNote, refundSummary, refundWarning } from '../plan/payments';
import { reloadAfterPlanChange } from '../plan/reload';
import { usePlans } from '../plan/usePlans';
import { Alert } from '../ui/alert';
import { Button, EmptyState, ErrorState, Header, Loading, Screen } from '../ui/components';
import { colors, GUTTER, HAIRLINE, spacing, type } from '../ui/theme';
import { useBack } from '../ui/useBack';

// "결제 내역": the caller's own payments only. There is no payment provider yet, so only a
// development build can refund, through the local server's switch.
export default function PaymentsScreen() {
  const back = useBack('/settings');
  const queryClient = useQueryClient();
  const plans = usePlans();
  const history = useInfiniteQuery({
    queryKey: ['payments'],
    queryFn: ({ pageParam }) => api.listMyPayments(pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });

  const refund = useMutation({
    mutationFn: async (paymentId: string) => {
      await devPlans?.refund(paymentId);
    },
    onSuccess: () => reloadAfterPlanChange(queryClient),
    onError: (error) => {
      // A photo may have arrived since the list was read.
      void history.refetch();
      Alert.alert('환불하지 못했어요', serverMessage(error));
    },
  });

  function confirmRefund(payment: Payment) {
    if (!plans.data) return;
    Alert.alert('환불을 요청할까요?', refundWarning(plans.data), [
      { text: '닫기', style: 'cancel' },
      { text: '환불 요청', style: 'destructive', onPress: () => refund.mutate(payment.paymentId) },
    ]);
  }

  if (history.isPending || plans.isPending) return <Loading />;
  if (history.isError || plans.isError) {
    const retry = () => {
      void history.refetch();
      void plans.refetch();
    };
    return <ErrorState message={errorMessage(history.error ?? plans.error)} onRetry={retry} />;
  }
  const payments = history.data.pages.flatMap((page) => page.payments);

  return (
    <Screen>
      <Header title="결제 내역" onBack={back} />
      <ScrollView contentContainerStyle={{ paddingHorizontal: GUTTER, paddingBottom: spacing.huge }}>
        {payments.length === 0 ? (
          <EmptyState title="결제 내역이 없어요" />
        ) : (
          <>
            {payments.map((payment) => {
              const note = refundNote(payment);
              return (
                <View key={payment.paymentId} style={styles.item}>
                  <View style={{ flexDirection: 'row', gap: spacing.md }}>
                    <Text numberOfLines={1} style={[type.bodyMedium, { flex: 1 }]}>
                      {payment.roomName}
                    </Text>
                    {isDeletedRoom(payment) && <Text style={type.caption}>지운 방</Text>}
                    <Text style={type.caption}>{paymentStatus(payment)}</Text>
                  </View>
                  <Text style={type.body}>
                    {paymentTitle(payment, plans.data)} · {paymentLine(payment)}
                  </Text>
                  {note && <Text style={type.caption}>{note}</Text>}
                  {payment.refundable && (
                    <View style={{ alignItems: 'flex-start', gap: spacing.xs, marginTop: spacing.sm }}>
                      <Button
                        title="환불 요청"
                        label={`${payment.roomName} 환불 요청`}
                        variant="outline"
                        size="sm"
                        disabled={!devPlans || refund.isPending}
                        onPress={() => confirmRefund(payment)}
                      />
                      {!devPlans && <Text style={type.small}>환불은 결제가 열리면 안내해 드려요.</Text>}
                    </View>
                  )}
                </View>
              );
            })}
            {history.hasNextPage && (
              <Button
                title="더 보기"
                variant="text"
                size="md"
                loading={history.isFetchingNextPage}
                onPress={() => void history.fetchNextPage()}
              />
            )}
            <Text style={[type.small, { marginTop: spacing.xl }]}>{refundSummary(plans.data)}</Text>
          </>
        )}
      </ScrollView>
    </Screen>
  );
}

const styles = StyleSheet.create({
  item: {
    paddingVertical: spacing.lg,
    gap: spacing.xs,
    borderBottomWidth: HAIRLINE,
    borderBottomColor: colors.line,
  },
});
