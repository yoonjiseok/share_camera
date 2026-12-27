import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';

import { AlbumView } from '../../../album/AlbumView';
import { deletionNotice, pastLockedNotice } from '../../../album/banners';
import { limitSummary } from '../../../album/limit';
import { saveMany } from '../../../album/save';
import { api } from '../../../api';
import { ApiError, errorMessage, isRoomClosed, isRoomDeleted } from '../../../api/errors';
import type { Gathering } from '../../../api/types';
import { gatheringCaption } from '../../../gathering/label';
import { StartGathering } from '../../../gathering/StartGathering';
import { dailyStartUsed } from '../../../gathering/startState';
import { useEndGathering } from '../../../gathering/useEndGathering';
import { dayOf, momentOf, stillKept } from '../../../plan/dates';
import { useCancelSubscription } from '../../../plan/useCancelSubscription';
import { usePlans } from '../../../plan/usePlans';
import { NewLinkSuggestion } from '../../../room/NewLinkSuggestion';
import { RoomClosed } from '../../../room/RoomClosed';
import { Alert } from '../../../ui/alert';
import {
  Avatar,
  Banner,
  Button,
  Chevron,
  Divider,
  ErrorState,
  Header,
  IconButton,
  LiveMark,
  Loading,
  Row,
  Screen,
  Section,
  SectionTitle,
} from '../../../ui/components';
import { formatDate, formatTime } from '../../../ui/format';
import { COVER_PHOTO_COUNT, CoverStrip } from '../../../ui/PhotoThumb';
import { colors, GUTTER, spacing, type } from '../../../ui/theme';
import { ShareRoomButton } from '../../../ui/ShareRoomButton';
import { useBack } from '../../../ui/useBack';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { useRefetchOnFocus } from '../../../ui/useRefetchOnFocus';
import { PhotoActions } from '../../../upload/PhotoActions';
import { UploadNotice } from '../../../upload/UploadNotice';

export default function RoomScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const back = useBack('/');
  const queryClient = useQueryClient();
  const { confirmEnd, ending } = useEndGathering();
  const plans = usePlans();
  const { confirmCancel, cancelling } = useCancelSubscription();

  // No websockets: a gathering a friend starts or ends shows up by reloading while the
  // screen is in view (not while the browser tab is hidden).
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
  const openId = room.data?.openGathering?.id;
  const openDetail = useQuery({
    queryKey: ['gathering', openId],
    queryFn: () => api.getGathering(openId as string),
    enabled: openId !== undefined,
    refetchInterval,
  });

  const reload = () => {
    void room.refetch();
    void gatherings.refetch();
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
      router.push(`/gatherings/${gathering.id}`);
    },
    onError: (error) => {
      if (isRoomClosed(error)) return;
      // Someone else started one first; show it.
      // Or today's start of a free room was used meanwhile.
      const stale = ['GATHERING_ALREADY_OPEN', 'FREE_ROOM_DAILY_LIMIT'];
      if (error instanceof ApiError && stale.includes(error.code)) refreshAll();
      Alert.alert('모임을 시작하지 못했어요', errorMessage(error));
    },
  });

  const errors = [room.error, gatherings.error, openDetail.error];
  if (errors.some(isRoomClosed)) return <RoomClosed roomId={roomId} deleted={errors.some(isRoomDeleted)} />;
  if (room.isPending) return <Loading />;
  if (room.isError) {
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  const { name, memberPreview, memberCount, openGathering, plan, prepaid, subscription, createdByMe } = room.data;
  // An event room is its album: one gathering, nothing to start or end.
  if (prepaid) return <AlbumView gatheringId={prepaid.eventGatheringId} asRoom />;
  const past = (gatherings.data?.gatherings ?? [])
    .filter((gathering) => gathering.status === 'closed')
    // Newest first.
    .sort((a, b) => b.number - a.number);
  const summary = openDetail.data ? limitSummary(openDetail.data) : null;
  const planStep = `/rooms/${roomId}/plan` as const;
  const lockDays = plans.data?.free.lockRetentionDays;
  // Set after the room's plan ended (subscription over, or refunded): photos are kept until then.
  const keptUntil = stillKept(room.data.retentionUntil);

  // Held back until the open gathering's own count is known, so it is not counted twice.
  const pastLocked =
    openGathering && !openDetail.data ? null : pastLockedNotice(room.data, summary?.lockedCount ?? 0);
  const deletion = deletionNotice(room.data);

  return (
    <Screen>
      <Header
        title={name}
        subtitle={`${memberCount}명${plan === 'subscription' ? ' · 구독 방' : ''}`}
        onBack={back}
        right={<IconButton name="settings" label="방 설정" onPress={() => router.push(`/rooms/${roomId}/manage`)} />}
      />
      <ScrollView
        contentContainerStyle={{ paddingBottom: spacing.huge }}
        >
        {openGathering ? (
          <Section style={styles.hero}>
            <View style={{ gap: spacing.xs }}>
              <LiveMark />
              <Text style={type.display}>{openGathering.name}</Text>
              <Text style={type.caption}>{gatheringCaption(openGathering)}</Text>
              <Text style={type.caption}>
                {formatTime(openGathering.startedAt)} 시작 ·{' '}
                {summary ? summary.countLabel : `${openGathering.photoCount}장`}
                {summary?.state === 'near' ? ' · 한도 임박' : ''}
              </Text>
            </View>
            <View style={{ gap: spacing.sm }}>
              <View style={{ flexDirection: 'row' }}>
                <PhotoActions gatheringId={openGathering.id} />
              </View>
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
              {openGathering.photoCount > 0 && (
                <Button
                  title="전체 저장"
                  icon="download"
                  variant="outline"
                  size="md"
                  onPress={() => saveMany({ gatheringId: openGathering.id, stillOpen: true })}
                />
              )}
              <ShareRoomButton roomId={roomId} roomName={name} />
            </View>
          </Section>
        ) : (
          <Section style={styles.hero}>
            <View style={{ gap: spacing.xs }}>
              <Text style={type.display}>오늘 모였나요?</Text>
              <Text style={[type.body, { color: colors.grey }]}>모임을 시작하고 방 링크를 친구들에게 보내 주세요.</Text>
            </View>
            <View style={{ gap: spacing.sm }}>
              <StartGathering
                usedToday={dailyStartUsed(room.data)}
                starting={start.isPending}
                onStart={() => start.mutate()}
              />
              <ShareRoomButton roomId={roomId} roomName={name} />
            </View>
          </Section>
        )}

        {room.data.inviteLinkPredatesKick && <NewLinkSuggestion roomId={roomId} />}
        <UploadNotice />

        {summary?.state === 'near' && openGathering && (
          <View style={{ marginBottom: spacing.sm }}>
            <Banner
              tone="neutral"
              title={`한도 임박 · ${summary.countLabel}`}
              message="한도를 넘은 사진은 친구들에게 잠겨 보여요"
              action="방 종류 보기"
              onAction={() => router.push(planStep)}
            />
          </View>
        )}

        {summary && summary.lockedCount > 0 && openGathering && (
          <View style={{ marginBottom: spacing.sm }}>
            <Banner
              title={`무료 ${summary.limit}장을 넘었어요`}
              message={`${summary.lockedCount}장이 잠겨 있어요${lockDays ? ` · ${lockDays}일 안에 방 종류를 바꾸면 풀려요` : ''}`}
              action="전부 보기"
              onAction={() => router.push(planStep)}
            />
          </View>
        )}

        {pastLocked && (
          <View style={{ marginBottom: spacing.sm }}>
            <Banner
              title={`지난 모임 사진 ${pastLocked.count}장이 잠겨 있어요`}
              message={`${formatDate(pastLocked.expiresAt)}부터 지워져요. 그 전에 방 종류를 바꾸면 모두 풀려요`}
              action="방 종류 보기"
              onAction={() => router.push(planStep)}
            />
          </View>
        )}

        {deletion && (
          <View style={{ marginBottom: spacing.sm }}>
            <Banner
              title={`사진 ${deletion.photoCount}장이 곧 지워져요`}
              message={`${formatDate(deletion.at)}부터 지워져요. 그 전에 내려받거나 방 종류를 바꿔 주세요`}
              action="방 종류 보기"
              onAction={() => router.push(planStep)}
            />
          </View>
        )}

        <Divider />
        <Section>
          <Row
            last
            label={`친구 ${memberCount}명, 친구 초대하기`}
            onPress={() => router.push(`/rooms/${roomId}/invite`)}>
            <View style={{ flexDirection: 'row' }}>
              {memberPreview.slice(0, 5).map((member, index) => (
                <View
                  key={member.userId}
                  style={{ marginLeft: index === 0 ? 0 : -8, borderRadius: 16, borderWidth: 2, borderColor: colors.surface }}>
                  <Avatar nickname={member.nickname} color={member.profileColor} size={28} />
                </View>
              ))}
            </View>
            <Text numberOfLines={1} style={[type.body, { flex: 1 }]}>
              친구 초대하기
            </Text>
            <Chevron />
          </Row>
        </Section>

        {subscription ? (
          <Banner
            tone="neutral"
            title={
              subscription.cancelRequestedAt
                ? `구독을 해지했어요 · ${momentOf(subscription.currentPeriodEnd)}까지`
                : `구독 방 · ${momentOf(subscription.currentPeriodEnd)}까지`
            }
            message={`${subscription.paidByMe ? '내가 결제 중이에요. ' : '방 만든 사람이 결제 중이에요. '}${
              subscription.cancelRequestedAt
                ? '그 뒤에는 무료 방이 돼요'
                : '구독하는 동안 장수 제한 없이 계속 보관해요'
            }`}
            action={subscription.paidByMe && !subscription.cancelRequestedAt && !cancelling ? '구독 해지' : undefined}
            onAction={() => confirmCancel(roomId, subscription.currentPeriodEnd)}
          />
        ) : keptUntil ? (
          <Banner
            title="무료 방으로 돌아왔어요"
            message={`지금까지 모은 사진은 ${dayOf(keptUntil)}까지 보관돼요. 새 사진에는 무료 한도가 적용돼요`}
            action="방 종류 보기"
            onAction={() => router.push(planStep)}
          />
        ) : (
          <Banner
            tone="neutral"
            title="무료로 쓰는 중이에요"
            message={createdByMe ? '행사나 정기 모임에 맞게 바꿀 수 있어요' : '방 종류는 방을 만든 사람이 바꿀 수 있어요'}
            action={createdByMe ? '방 종류 바꾸기' : '방 종류 보기'}
            onAction={() => router.push(planStep)}
          />
        )}

        <SectionTitle>지난 모임</SectionTitle>
        {gatherings.isPending ? (
          <Section>
            <Text style={[type.caption, styles.note]}>불러오는 중이에요…</Text>
          </Section>
        ) : gatherings.isError ? (
          <Section style={{ gap: spacing.md, alignItems: 'flex-start' }}>
            <Text style={[type.caption, styles.note]}>{errorMessage(gatherings.error)}</Text>
            <Button title="다시 시도" variant="outline" size="sm" onPress={() => void gatherings.refetch()} />
          </Section>
        ) : past.length === 0 ? (
          <Section>
            <Text style={[type.caption, styles.note]}>
              아직 끝난 모임이 없어요. 모임이 끝나면 여기에 앨범이 쌓여요.
            </Text>
          </Section>
        ) : (
          <View style={{ gap: spacing.xxl, marginTop: spacing.sm }}>
            {past.map((gathering) => (
              <GatheringEntry
                key={gathering.id}
                gathering={gathering}
                onPress={() => router.push(`/gatherings/${gathering.id}`)}
              />
            ))}
          </View>
        )}
      </ScrollView>
    </Screen>
  );
}

function GatheringEntry({ gathering, onPress }: { gathering: Gathering; onPress: () => void }) {
  const total = gathering.photoCount;
  const cover = useQuery({
    queryKey: ['photos', gathering.id, 'cover'],
    queryFn: () => api.listPhotos(gathering.id, { limit: COVER_PHOTO_COUNT }),
    enabled: total > 0,
  });
  const photos = cover.data?.photos ?? [];
  const label = gatheringCaption(gathering);

  // Each gathering is its own album: its photos, its name, then which gathering of the room
  // it was and when. The save button sits beside the text, outside the pressable album.
  return (
    <View>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={`${gathering.name}, ${label}, 사진 ${total}장`}
        onPress={onPress}
        style={({ pressed }) => ({ gap: spacing.sm, opacity: pressed ? 0.7 : 1 })}>
        <CoverStrip photos={photos} total={total} />
        <View style={[styles.entryText, total > 0 && { paddingRight: GUTTER + SAVE_WIDTH + spacing.md }]}>
          <Text numberOfLines={1} style={type.bodyMedium}>
            {gathering.name}
          </Text>
          <Text numberOfLines={1} style={type.caption}>
            {label} · {total > 0 ? `${total}장` : '사진 없음'}
          </Text>
        </View>
      </Pressable>
      {total > 0 && (
        <Button
          title="전체 저장"
          label={`${gathering.name} ${label} 전체 저장`}
          icon="download"
          variant="outline"
          size="sm"
          style={styles.entrySave}
          onPress={() => saveMany({ gatheringId: gathering.id })}
        />
      )}
    </View>
  );
}

// Width kept free beside an entry's text for its save button.
const SAVE_WIDTH = 118;

const styles = StyleSheet.create({
  hero: { paddingTop: spacing.xl, paddingBottom: spacing.xxxl, gap: spacing.xxl },
  note: { paddingVertical: spacing.sm },
  entryText: { paddingHorizontal: GUTTER, minHeight: 44, justifyContent: 'center' },
  // Centred on the two text lines under the photo strip.
  entrySave: { position: 'absolute', right: GUTTER, bottom: 4, width: SAVE_WIDTH },
});
