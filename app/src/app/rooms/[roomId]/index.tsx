import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { Pressable, RefreshControl, ScrollView, Text, View } from 'react-native';

import { limitSummary } from '../../../album/limit';
import { api } from '../../../api';
import { ApiError, errorMessage } from '../../../api/errors';
import type { Gathering } from '../../../api/types';
import { useAuth } from '../../../auth/AuthContext';
import { coveredBy, daysText } from '../../../billing/coverage';
import { useEndGathering } from '../../../gathering/useEndGathering';
import { Alert } from '../../../ui/alert';
import {
  Avatar,
  Banner,
  Button,
  Card,
  ErrorState,
  Header,
  IconButton,
  Loading,
  Screen,
  SectionTitle,
} from '../../../ui/components';
import { formatDate, formatDateTime } from '../../../ui/format';
import { Icon } from '../../../ui/Icon';
import { COVER_PHOTO_COUNT, CoverRow } from '../../../ui/PhotoThumb';
import { colors, font, radius, spacing, type } from '../../../ui/theme';
import { useRefetchOnFocus } from '../../../ui/useRefetchOnFocus';
import { UploadNotice } from '../../../upload/UploadNotice';

export default function RoomScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const queryClient = useQueryClient();
  const { confirmEnd, ending } = useEndGathering();
  const { state } = useAuth();
  const myId = state.status === 'signedIn' ? state.user.id : '';

  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });
  // Who covers the room and until when its photos are kept. Extra information: the room
  // still shows without it.
  const coverage = useQuery({ queryKey: ['coverage', roomId], queryFn: () => api.getRoomCoverage(roomId) });
  const gatherings = useQuery({
    queryKey: ['gatherings', roomId],
    queryFn: () => api.listGatherings(roomId),
  });
  const openId = room.data?.openGathering?.id;
  const openDetail = useQuery({
    queryKey: ['gathering', openId],
    queryFn: () => api.getGathering(openId as string),
    enabled: openId !== undefined,
  });

  const reload = () => {
    void room.refetch();
    void gatherings.refetch();
    void coverage.refetch();
    if (openId) void openDetail.refetch();
  };
  useRefetchOnFocus(reload);

  const refreshAll = () => {
    void queryClient.invalidateQueries({ queryKey: ['room', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['gatherings', roomId] });
    void queryClient.invalidateQueries({ queryKey: ['rooms'] });
  };

  const start = useMutation({
    mutationFn: () => api.startGathering(roomId),
    onSuccess: (gathering) => {
      refreshAll();
      router.push(`/gatherings/${gathering.id}/camera`);
    },
    onError: (error) => {
      // Someone else started one first; show it.
      if (error instanceof ApiError && error.code === 'GATHERING_ALREADY_OPEN') refreshAll();
      Alert.alert('모임을 시작하지 못했어요', errorMessage(error));
    },
  });

  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, members, memberCount, openGathering, subscribed } = room.data;
  const past = (gatherings.data?.gatherings ?? [])
    .filter((gathering) => gathering.status === 'closed')
    .sort((a, b) => (a.startedAt < b.startedAt ? 1 : -1));
  const summary = openDetail.data ? limitSummary(openDetail.data) : null;
  const paywall = `/paywall?roomId=${roomId}` as const;
  const lockDays = daysText(coverage.data?.lockRetentionDays);
  // Set when the room stopped being a subscribed room: existing photos are kept until then.
  const keptUntil = !subscribed ? (coverage.data?.retentionUntil ?? null) : null;

  return (
    <Screen>
      <Header
        title={name}
        subtitle={`${memberCount}명${subscribed ? ' · 구독 방' : ''}`}
        onBack={() => router.back()}
        right={<IconButton name="settings" label="방 설정" onPress={() => router.push(`/rooms/${roomId}/manage`)} />}
      />
      <ScrollView
        contentContainerStyle={{ padding: spacing.lg, gap: spacing.md }}
        refreshControl={<RefreshControl refreshing={room.isRefetching} onRefresh={reload} tintColor={colors.accent} />}>
        {openGathering ? (
          <Card>
            <View style={{ gap: 2 }}>
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
                <View style={{ width: 8, height: 8, borderRadius: 4, backgroundColor: colors.accent }} />
                <Text style={{ fontFamily: font.bold, fontSize: 13, color: colors.accent }}>모임 중</Text>
              </View>
              <Text style={type.heading}>{openGathering.name}</Text>
              <Text style={type.caption}>
                {formatDateTime(openGathering.startedAt)} 시작 ·{' '}
                {summary ? summary.countLabel : `${openGathering.photoCount}장`}
                {summary?.state === 'near' ? ' · 한도 임박' : ''}
              </Text>
            </View>
            <Button
              title="카메라 열기"
              icon="camera"
              onPress={() => router.push(`/gatherings/${openGathering.id}/camera`)}
            />
            <View style={{ flexDirection: 'row', gap: spacing.sm }}>
              <Button
                title="앨범 보기"
                variant="outline"
                size="md"
                style={{ flex: 1 }}
                onPress={() => router.push(`/gatherings/${openGathering.id}`)}
              />
              <Button
                title="모임 끝내기"
                variant="outline"
                size="md"
                style={{ flex: 1 }}
                loading={ending}
                onPress={() => confirmEnd(openGathering)}
              />
            </View>
          </Card>
        ) : (
          <Card>
            <View style={{ gap: 2 }}>
              <Text style={type.heading}>오늘 모였나요?</Text>
              <Text style={type.caption}>모임을 시작하면 방 친구들에게 알림이 가요.</Text>
            </View>
            <Button title="모임 시작하기" onPress={() => start.mutate()} loading={start.isPending} />
          </Card>
        )}

        <UploadNotice />

        {summary && summary.lockedCount > 0 && openGathering && (
          <Banner
            title={`무료 ${summary.limit}장을 넘었어요`}
            message={`${summary.lockedCount}장이 잠겨 있어요${lockDays ? ` · ${lockDays} 안에 구독하면 풀려요` : ''}`}
            action="전부 보기"
            onAction={() => router.push(`${paywall}&gatheringId=${openGathering.id}`)}
          />
        )}

        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`친구 ${memberCount}명, 친구 초대하기`}
          onPress={() => router.push(`/rooms/${roomId}/invite`)}
          style={({ pressed }) => ({
            backgroundColor: colors.surface,
            borderRadius: radius.card,
            paddingVertical: spacing.md,
            paddingHorizontal: spacing.lg,
            flexDirection: 'row',
            alignItems: 'center',
            gap: spacing.md,
            opacity: pressed ? 0.7 : 1,
          })}>
          <View style={{ flexDirection: 'row' }}>
            {members.slice(0, 5).map((member, index) => (
              <View
                key={member.userId}
                style={{ marginLeft: index === 0 ? 0 : -8, borderRadius: 18, borderWidth: 2, borderColor: colors.surface }}>
                <Avatar nickname={member.nickname} color={member.profileColor} />
              </View>
            ))}
          </View>
          <Text numberOfLines={1} style={[type.bodyMedium, { flex: 1 }]}>
            친구 초대하기
          </Text>
          <Icon name="chevron" size={20} color={colors.grey} />
        </Pressable>

        {subscribed ? (
          <Banner
            tone="neutral"
            title="구독 방이에요"
            message={`${coverage.data ? coveredBy(coverage.data, members, myId) : '멤버의 구독'}으로 장수 제한 없이 계속 보관해요`}
            action="구독 보기"
            onAction={() => router.push(paywall)}
          />
        ) : keptUntil ? (
          <Banner
            title="지금은 구독 방이 아니에요"
            message={`지금까지 모은 사진은 ${formatDate(keptUntil)}까지 보관돼요. 새 사진에는 무료 한도가 적용돼요`}
            action="구독 보기"
            onAction={() => router.push(paywall)}
          />
        ) : (
          <Banner
            tone="neutral"
            title="무료로 쓰는 중이에요"
            message="멤버 한 명만 구독해도 장수 제한 없이 계속 보관해요"
            action="구독 보기"
            onAction={() => router.push(paywall)}
          />
        )}

        <SectionTitle>지난 모임</SectionTitle>
        {gatherings.isPending ? (
          <Card>
            <Text style={type.caption}>불러오는 중이에요…</Text>
          </Card>
        ) : gatherings.isError ? (
          <Card>
            <Text style={type.caption}>{errorMessage(gatherings.error)}</Text>
            <Button title="다시 시도" variant="outline" size="md" onPress={() => void gatherings.refetch()} />
          </Card>
        ) : past.length === 0 ? (
          <Card>
            <Text style={type.caption}>아직 끝난 모임이 없어요. 모임이 끝나면 여기에 앨범이 쌓여요.</Text>
          </Card>
        ) : (
          past.map((gathering) => (
            <GatheringCard
              key={gathering.id}
              gathering={gathering}
              onPress={() => router.push(`/gatherings/${gathering.id}`)}
            />
          ))
        )}
      </ScrollView>
    </Screen>
  );
}

function GatheringCard({ gathering, onPress }: { gathering: Gathering; onPress: () => void }) {
  const total = gathering.photoCount;
  const cover = useQuery({
    queryKey: ['photos', gathering.id, 'cover'],
    queryFn: () => api.listPhotos(gathering.id, { limit: COVER_PHOTO_COUNT }),
    enabled: total > 0,
  });
  const photos = cover.data?.photos ?? [];

  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${gathering.name}, ${formatDate(gathering.startedAt)}, 사진 ${total}장`}
      onPress={onPress}
      style={({ pressed }) => ({
        backgroundColor: colors.surface,
        borderRadius: radius.card,
        padding: 14,
        gap: spacing.md,
        opacity: pressed ? 0.7 : 1,
      })}>
      <CoverRow photos={photos} total={total} />
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.md }}>
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text numberOfLines={1} style={type.cardTitle}>
            {gathering.name}
          </Text>
          <Text style={type.caption}>
            {formatDate(gathering.startedAt)} · {total > 0 ? `${total}장` : '사진 없음'}
          </Text>
        </View>
        <Icon name="chevron" size={20} color={colors.grey} />
      </View>
    </Pressable>
  );
}
