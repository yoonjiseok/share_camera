import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams } from 'expo-router';
import { useEffect, useState } from 'react';
import { ScrollView, StyleSheet, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { coveredBy, daysText } from '../billing/coverage';
import {
  BillingError,
  billingAvailable,
  getStorePrice,
  openSubscriptionManagement,
  purchaseSubscription,
  restoreSubscription,
  storeName,
} from '../billing/purchases';
import { Alert } from '../ui/alert';
import { Button, ErrorState, IconButton, Loading, Screen } from '../ui/components';
import { formatDate, formatMonthlyPrice } from '../ui/format';
import { LockTile, MoreTile, PhotoThumb } from '../ui/PhotoThumb';
import { colors, GUTTER, HAIRLINE, PHOTO_GAP, radius, spacing, type } from '../ui/theme';
import { useBack } from '../ui/useBack';

const BILLING_MESSAGES: Record<BillingError['reason'], string> = {
  not_configured: '아직 이 앱에서 결제를 쓸 수 없어요.',
  no_product: '구독 상품을 불러오지 못했어요. 잠시 뒤 다시 시도해 주세요.',
  failed: '결제를 마치지 못했어요. 결제되지 않았다면 다시 시도해 주세요.',
};

// The subscription belongs to the person: one subscription makes every room they are in
// unlimited for all its members. Opened from a room (lock banner, room settings) with
// `roomId` (and `gatheringId` for the locked photos), or from settings without either.
export default function PaywallScreen() {
  const { roomId, gatheringId } = useLocalSearchParams<{ roomId?: string; gatheringId?: string }>();
  const close = useBack(roomId ? `/rooms/${roomId}` : '/settings');
  const queryClient = useQueryClient();
  const { state } = useAuth();
  const userId = state.status === 'signedIn' ? state.user.id : '';
  const [busy, setBusy] = useState<'purchase' | 'restore' | null>(null);
  // After the store confirms, the server still has to hear about it: keep checking for a while.
  const [waitingForServer, setWaitingForServer] = useState(false);

  const subscription = useQuery({
    queryKey: ['mySubscription'],
    queryFn: api.getMySubscription,
    refetchInterval: (query) => (waitingForServer && query.state.data?.status !== 'active' ? 2000 : false),
  });
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId as string),
    enabled: roomId !== undefined,
  });
  const coverage = useQuery({
    queryKey: ['coverage', roomId],
    queryFn: () => api.getRoomCoverage(roomId as string),
    enabled: roomId !== undefined,
  });
  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId as string),
    enabled: gatheringId !== undefined,
  });
  const cover = useQuery({
    queryKey: ['photos', gatheringId, 'cover'],
    queryFn: () => api.listPhotos(gatheringId as string, { limit: 4 }),
    enabled: gatheringId !== undefined,
  });
  const storePrice = useQuery({
    queryKey: ['storePrice', userId],
    queryFn: () => getStorePrice(userId),
    enabled: userId !== '' && billingAvailable,
    staleTime: Infinity,
  });

  const active = subscription.data?.status === 'active';
  useEffect(() => {
    if (!active) return;
    // Locked photos open and limits go away in every room I am in: reload what shows them.
    void queryClient.invalidateQueries({ queryKey: ['room'] });
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
    void queryClient.invalidateQueries({ queryKey: ['coverage'] });
    void queryClient.invalidateQueries({ queryKey: ['gathering'] });
    void queryClient.invalidateQueries({ queryKey: ['photos'] });
  }, [active, queryClient]);

  // Stop checking after a while; the screen shows the real state again on its next load.
  useEffect(() => {
    if (!waitingForServer) return;
    const timer = setTimeout(() => setWaitingForServer(false), 30_000);
    return () => clearTimeout(timer);
  }, [waitingForServer]);

  if (subscription.isPending) return <Loading />;
  if (subscription.isError) {
    return <ErrorState message={errorMessage(subscription.error)} onRetry={() => void subscription.refetch()} />;
  }

  const { status, currentPeriodEnd, priceKrw } = subscription.data;
  // The room this was opened from, when there is one. Extra context only: the screen works without it.
  const roomName = room.data?.name;
  const members = room.data?.members ?? [];
  const roomCoverage = coverage.data;
  // Another member's subscription already keeps this room unlimited.
  const coveredByOther = Boolean(roomCoverage?.subscribed && !roomCoverage.coveredByMe && !active);
  const lockedCount = gathering.data?.lockedCount ?? 0;
  // The limit comes from the server (null: no limit applies), never from the subscription state.
  const limit = gathering.data?.photoLimit ?? null;
  const confirming = waitingForServer && !active;
  const price = storePrice.data ? `월 ${storePrice.data}` : formatMonthlyPrice(priceKrw);
  // Day counts are the server's; without one the sentence is written without a number.
  const freeDays = daysText(subscription.data.freeRetentionDays);
  const lockDays = daysText(subscription.data.lockRetentionDays);
  const graceDays = daysText(subscription.data.graceDays);

  async function run(kind: 'purchase' | 'restore') {
    setBusy(kind);
    try {
      if (kind === 'purchase') {
        if ((await purchaseSubscription(userId)) === 'cancelled') return;
      } else {
        await restoreSubscription(userId);
      }
      setWaitingForServer(true);
      void subscription.refetch();
    } catch (error) {
      const message = error instanceof BillingError ? BILLING_MESSAGES[error.reason] : errorMessage(error);
      Alert.alert(kind === 'purchase' ? '구독하지 못했어요' : '복원하지 못했어요', message);
    } finally {
      setBusy(null);
    }
  }

  const benefits = [
    {
      title: '장수 제한 없음',
      detail: limit ? `무료는 모임 한 번에 ${limit}장까지` : '무료는 모임마다 장수 한도가 있어요',
    },
    {
      title: '계속 보관',
      detail: freeDays
        ? `무료는 모임 뒤 ${freeDays}, 구독자가 방에 있는 동안은 계속 보관해요`
        : '구독자가 방에 있는 동안 사진이 사라지지 않아요',
    },
    {
      title: '잠긴 사진 바로 열림',
      detail: lockDays
        ? `잠긴 사진은 ${lockDays} 안에 구독하면 모두에게 풀려요`
        : '내가 있는 방의 잠긴 사진이 모두에게 풀려요',
    },
  ];

  return (
    <Screen>
      <View style={{ paddingHorizontal: spacing.sm, paddingTop: spacing.xs, alignItems: 'flex-end' }}>
        <IconButton name="close" label="닫기" onPress={close} />
      </View>
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.xxl }}>
        {lockedCount > 0 && (
          <View aria-hidden style={{ flexDirection: 'row', gap: PHOTO_GAP, marginBottom: spacing.xxxl }}>
            {[0, 1].map((index) => {
              const photo = cover.data?.photos.filter((item) => item.thumbUrl)[index];
              return (
                <PhotoThumb
                  key={index}
                  index={index}
                  photoId={photo?.id ?? null}
                  thumbUrl={photo?.thumbUrl ?? null}
                  style={styles.tile}
                />
              );
            })}
            <LockTile style={styles.tile} />
            <LockTile style={styles.tile} />
            {lockedCount > 3 ? (
              <MoreTile count={lockedCount - 2} label="" style={styles.tile} />
            ) : (
              <LockTile style={styles.tile} />
            )}
          </View>
        )}

        <View style={styles.body}>
          {active ? (
            <View style={{ gap: spacing.md }}>
              <Text accessibilityRole="header" style={styles.headline}>
                구독 중이에요
              </Text>
              <Text style={[type.body, { color: colors.grey }]}>
                내가 들어가 있는 모든 방이 멤버 모두에게 장수 제한 없이 계속 보관돼요.
                {currentPeriodEnd ? `\n지금 결제 기간은 ${formatDate(currentPeriodEnd)}까지예요.` : ''}
              </Text>
            </View>
          ) : (
            <View style={{ gap: spacing.md }}>
              <Text accessibilityRole="header" style={styles.headline}>
                {lockedCount > 0 ? `잠긴 ${lockedCount}장까지,` : '장수 걱정 없이,'}
                {'\n'}전부 원본으로
              </Text>
              <Text style={[type.body, { color: colors.grey }]}>
                한 번 구독하면 내가 들어가 있는 모든 방이{'\n'}멤버 모두에게 장수 제한 없이 열려요.
              </Text>
              {coveredByOther && roomCoverage && (
                <Text style={styles.note}>
                  {roomName ?? '이'} 방은 {coveredBy(roomCoverage, members, userId)}으로 이미 제한 없이 쓰고 있어요. 이 방
                  때문에 따로 구독하지 않아도 돼요.
                </Text>
              )}
              {status === 'expired' && (
                <Text style={styles.note}>
                  내 구독이 끝났어요.
                  {roomCoverage?.retentionUntil && !roomCoverage.subscribed
                    ? ` ${roomName ?? '이'} 방에 지금까지 모은 사진은 ${formatDate(roomCoverage.retentionUntil)}까지 보관되고, 새 사진에는 무료 한도가 적용돼요.`
                    : ''}
                </Text>
              )}
              {status !== 'expired' && roomCoverage?.retentionUntil && !roomCoverage.subscribed && (
                <Text style={styles.note}>
                  {roomName ?? '이'} 방은 지금 구독 방이 아니에요. 지금까지 모은 사진은{' '}
                  {formatDate(roomCoverage.retentionUntil)}까지 보관되고, 새 사진에는 무료 한도가 적용돼요.
                </Text>
              )}
            </View>
          )}

          <View>
            {benefits.map((benefit) => (
              <View key={benefit.title} style={styles.benefit}>
                <Text style={type.bodyMedium}>{benefit.title}</Text>
                <Text style={type.caption}>{benefit.detail}</Text>
              </View>
            ))}
            <View style={styles.price}>
              <Text style={[type.caption, { flex: 1 }]}>
                {room.data ? `한 명이 구독하면\n방 ${room.data.memberCount}명 모두 적용돼요` : '한 번 구독으로\n내 모든 방에 적용돼요'}
              </Text>
              <View style={{ alignItems: 'flex-end' }}>
                <Text style={[type.title, { fontSize: 22 }]}>{price}</Text>
                <Text style={type.small}>언제든 해지</Text>
              </View>
            </View>
          </View>

          <Text style={type.small}>
            해지는 {storeName}의 구독 관리에서 할 수 있어요. 해지해도 결제 기간이 끝날 때까지는 그대로 쓸 수 있어요. 그
            뒤에는 다른 구독자가 없는 방의 새 사진에 무료 한도가 적용되고, 그때까지 모은 사진은{' '}
            {graceDays ? `${graceDays} 동안` : '정해진 기간 동안'} 그대로 내려받을 수 있어요.
          </Text>
        </View>
      </ScrollView>

      <View style={styles.footer}>
        {active ? (
          <>
            <Button title="구독 관리 · 해지" variant="outline" onPress={() => openSubscriptionManagement()} />
            <Button title="닫기" variant="text" size="sm" onPress={close} />
          </>
        ) : (
          <>
            {confirming && (
              <Text accessibilityLiveRegion="polite" style={[type.caption, { textAlign: 'center', marginBottom: spacing.xs }]}>
                결제를 확인하고 있어요. 잠시만 기다려 주세요.
              </Text>
            )}
            <Button
              title="구독 시작하기"
              disabled={busy === 'restore'}
              loading={busy === 'purchase' || confirming}
              onPress={() => void run('purchase')}
            />
            <View style={{ flexDirection: 'row', justifyContent: 'center' }}>
              <Button title="나중에 할게요" variant="text" size="sm" onPress={close} />
              <Button
                title="구매 복원"
                variant="text"
                size="sm"
                loading={busy === 'restore'}
                disabled={busy === 'purchase'}
                onPress={() => void run('restore')}
              />
            </View>
          </>
        )}
      </View>
    </Screen>
  );
}

const styles = StyleSheet.create({
  tile: { flex: 1, aspectRatio: 1 },
  body: { paddingHorizontal: GUTTER, paddingTop: spacing.sm, gap: spacing.xxxl },
  headline: { ...type.display, fontSize: 30, lineHeight: 43, letterSpacing: -0.9 },
  // A small highlight: rose text on the lightest rose tint.
  note: {
    ...type.caption,
    color: colors.accentInk,
    backgroundColor: colors.accentTint,
    borderRadius: radius.control,
    paddingVertical: spacing.md,
    paddingHorizontal: 14,
    marginTop: spacing.xs,
  },
  benefit: { paddingVertical: 14, gap: 2, borderTopWidth: HAIRLINE, borderTopColor: colors.line },
  price: {
    paddingVertical: spacing.lg,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
    borderTopWidth: HAIRLINE,
    borderBottomWidth: HAIRLINE,
    borderTopColor: colors.ink,
    borderBottomColor: colors.line,
  },
  footer: {
    paddingHorizontal: GUTTER,
    paddingTop: spacing.md,
    paddingBottom: spacing.lg,
    gap: spacing.xs,
    borderTopWidth: HAIRLINE,
    borderTopColor: colors.line,
  },
});
