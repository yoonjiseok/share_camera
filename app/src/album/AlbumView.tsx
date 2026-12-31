import { type InfiniteData, useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { Redirect, useIsFocused, useRouter } from 'expo-router';
import { type ReactNode, useEffect, useMemo, useState } from 'react';
import { ActivityIndicator, FlatList, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';

import { deletionNotice } from './banners';
import { MemberPicker } from './MemberPicker';
import { EventHeader } from './EventHeader';
import { earliestLockExpiry, gridTiles, isViewable, limitSummary, tileKind, type GridTile } from './limit';
import { PhotoViewer } from './PhotoViewer';
import { gatheringSignature, shouldReloadPhotos } from './polling';
import { saveMany } from './save';
import { api } from '../api';
import { errorMessage, isRoomClosed, isRoomDeleted } from '../api/errors';
import type { GatheringDetail, Member, Photo, PhotoPage, PhotoSort } from '../api/types';
import { useAuth } from '../auth/AuthContext';
import { OPEN_GATHERING_POLL_MS } from '../constants';
import { gatheringCaption } from '../gathering/label';
import { useEndGathering } from '../gathering/useEndGathering';
import { importAvailability } from '../importing/deadline';
import { pickFiles } from '../importing/pickFiles';
import { setSelection } from '../importing/selection';
import { dayOf, stillKept, windowState } from '../plan/dates';
import { refreshRoom, removeInBatches } from '../room/remove';
import { RoomClosed } from '../room/RoomClosed';
import { albumBar, albumStatus } from '../room/roomScreen';
import { Alert } from '../ui/alert';
import {
  Banner,
  Button,
  Chip,
  EmptyState,
  ErrorState,
  Header,
  IconButton,
  LiveMark,
  Loading,
  Screen,
  Sheet,
  SheetItem,
} from '../ui/components';
import { formatDate, formatDateTime, formatDuration, formatTime } from '../ui/format';
import { Icon } from '../ui/Icon';
import { LockTile, MoreTile, PhotoThumb, VideoBadge } from '../ui/PhotoThumb';
import { colors, font, GUTTER, HAIRLINE, PHOTO_GAP, spacing, type } from '../ui/theme';
import { ShareRoomButton } from '../ui/ShareRoomButton';
import { useBack } from '../ui/useBack';
import { useRefetchOnFocus } from '../ui/useRefetchOnFocus';
import { PhotoActions } from '../upload/PhotoActions';
import { UploadNotice } from '../upload/UploadNotice';

const COLUMNS = 3;
const GAP = PHOTO_GAP;
const PAGE_SIZE = 60;
// Past this many people a chip each would be an endless row: a searchable list instead.
const MAX_MEMBER_CHIPS = 8;
// A reload fetches every page seen so far, so someone far down a big album is not polled.
const MAX_POLLED_PAGES = 3;

// `listed`: the gathering's signature when this page was asked for.
type ListedPage = PhotoPage & { listed?: string };

// The album as the room screen's photos tab: the screen and its header are the room's.
export type InRoom = {
  // Above the photos and below them, scrolling with them.
  top?: ReactNode;
  bottom?: ReactNode;
  // The gathering while it is being looked at or selected from, null otherwise.
  onHold: (gatheringId: string | null) => void;
  onClosed: (deleted: boolean) => void;
};

// One gathering's photos: a screen of its own, or the photos tab of the room screen
// (`inRoom`), which shows the open gathering, or an event room's one gathering.
export function AlbumView({ gatheringId, inRoom }: { gatheringId: string; inRoom?: InRoom }) {
  const embedded = inRoom !== undefined;
  const onHold = inRoom?.onHold;
  const onClosed = inRoom?.onClosed;
  const router = useRouter();
  const queryClient = useQueryClient();
  const focused = useIsFocused();
  const { state } = useAuth();
  const myId = state.status === 'signedIn' ? state.user.id : '';
  const { confirmEnd, ending } = useEndGathering();

  const [uploaderId, setUploaderId] = useState<string | undefined>();
  const [sort, setSort] = useState<PhotoSort>('recent');
  const [gridWidth, setGridWidth] = useState(0);
  const [selected, setSelected] = useState<Set<string> | null>(null);
  const [viewerIndex, setViewerIndex] = useState<number | null>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const [working, setWorking] = useState<string | null>(null);
  const [picking, setPicking] = useState(false);
  // Who was picked in "친구 고르기", for the chip's name.
  const [chosen, setChosen] = useState<Member | null>(null);

  // The album is behind the viewer then: reloading it would only shift what is being looked at.
  const viewing = viewerIndex !== null;
  const busy = viewing || selected !== null;
  useEffect(() => {
    if (!busy || !onHold) return;
    onHold(gatheringId);
    return () => onHold(null);
  }, [busy, gatheringId, onHold]);
  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId),
    // No websockets: while the gathering is open and this album is on screen, reload periodically.
    refetchInterval: (query) =>
      focused && !isRoomClosed(query.state.error) && query.state.data?.status === 'open' ? OPEN_GATHERING_POLL_MS : false,
  });
  const open = gathering.data?.status === 'open';
  const roomId = gathering.data?.roomId;
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId as string),
    enabled: roomId !== undefined,
    // Guests keep arriving at an event.
    refetchInterval: (query) =>
      focused && !isRoomClosed(query.state.error) && embedded && query.state.data?.prepaid ? OPEN_GATHERING_POLL_MS * 3 : false,
  });
  const photos = useInfiniteQuery({
    queryKey: ['photos', gatheringId, { uploaderId, sort }],
    queryFn: async ({ pageParam }): Promise<ListedPage> => {
      // Read before asking: a change during the request then shows as a difference.
      const known = queryClient.getQueryData<GatheringDetail>(['gathering', gatheringId]);
      const listed = known && gatheringSignature(known);
      const page = await api.listPhotos(gatheringId, { uploaderId, sort, cursor: pageParam, limit: PAGE_SIZE });
      return { ...page, listed };
    },
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    // Only while there is nothing to show (the first load failed): tried again periodically.
    refetchInterval: (query) =>
      focused && !viewing && open && !query.state.data && !isRoomClosed(query.state.error) ? OPEN_GATHERING_POLL_MS : false,
  });

  // The list is not polled: it is fetched again when the polled gathering says it changed.
  const signature = gathering.data && gatheringSignature(gathering.data);
  const allowed =
    focused &&
    !viewing &&
    !isRoomClosed(gathering.error) &&
    !isRoomClosed(photos.error) &&
    (photos.data?.pages.length ?? 0) <= MAX_POLLED_PAGES;
  const { data: listData, dataUpdatedAt: listedAt, refetch: refetchPhotos } = photos;
  const listed = listData?.pages[0]?.listed;
  const polledAt = gathering.dataUpdatedAt;
  useEffect(() => {
    if (signature === undefined || !listData) return;
    if (listed === undefined) {
      // Fetched before the gathering was known (both load at once): it counts as of now.
      queryClient.setQueryData<InfiniteData<ListedPage>>(
        ['photos', gatheringId, { uploaderId, sort }],
        (data) => data && { ...data, pages: data.pages.map((page) => ({ ...page, listed: signature })) },
        { updatedAt: listedAt },
      );
      return;
    }
    const ageMs = Date.now() - listedAt;
    if (shouldReloadPhotos({ allowed, open, sort, signature, listed, ageMs })) {
      void refetchPhotos({ cancelRefetch: false });
    }
    // `polledAt` also runs this when a poll changed nothing, for the age of the list.
  }, [polledAt, signature, listData, listed, listedAt, allowed, open, sort, uploaderId, gatheringId, queryClient, refetchPhotos]);

  const reload = () => {
    void room.refetch();
    void gathering.refetch();
    // Shares a request the effect above may have just started.
    void photos.refetch({ cancelRefetch: false });
  };
  useRefetchOnFocus(reload);
  // An event room's earlier gatherings (from before it was paid for) stay reachable.
  const gatherings = useQuery({
    queryKey: ['gatherings', roomId],
    queryFn: () => api.listGatherings(roomId as string),
    enabled: embedded && roomId !== undefined,
  });

  const all = useMemo(() => photos.data?.pages.flatMap((page) => page.photos) ?? [], [photos.data]);
  const viewable = useMemo(() => all.filter(isViewable), [all]);
  const tiles = useMemo(() => gridTiles(all), [all]);
  const back = useBack(roomId ? `/rooms/${roomId}` : '/');
  // Nothing left to view: the viewer must not come back when a photo arrives.
  if (viewerIndex !== null && viewable.length === 0 && !photos.isFetching) setViewerIndex(null);

  const errors = [gathering.error, room.error, photos.error];
  const closed = errors.some(isRoomClosed);
  const deleted = errors.some(isRoomDeleted);
  useEffect(() => {
    if (closed) onClosed?.(deleted);
  }, [closed, deleted, onClosed]);
  if (closed) {
    // In the room screen, that screen says it.
    return embedded ? null : <RoomClosed roomId={roomId} gatheringId={gatheringId} deleted={deleted} />;
  }
  if (gathering.isPending || (roomId !== undefined && room.isPending)) return <Loading />;
  if (gathering.isError) {
    return <ErrorState message={errorMessage(gathering.error)} onRetry={() => void gathering.refetch()} />;
  }

  const detail = gathering.data;
  const summary = limitSummary(detail);
  // Few people: a chip each, and the preview holds all of them.
  const members = room.data?.memberPreview ?? [];
  // Only the room's creator may take out other people's photos.
  const moderator = room.data?.createdByMe === true;
  const lockExpiry = earliestLockExpiry(all);
  const planStep = `/rooms/${detail.roomId}/plan` as const;
  const data = room.data;
  // Set on an event room's one gathering; earlier gatherings of that room show as usual.
  const prepaid = data?.prepaid?.eventGatheringId === detail.id ? data.prepaid : null;
  // The event album is the room screen: one address for it.
  if (prepaid && !embedded) return <Redirect href={`/rooms/${detail.roomId}`} />;
  const phase = prepaid ? windowState(prepaid) : null;
  // Videos go to the event gathering of a prepaid room only.
  const video = prepaid && data?.video.allowed ? data.video : undefined;
  // Whether photos can be added right now.
  const adding = prepaid ? phase === 'during' : open;
  const importing = prepaid ? (phase === 'during' ? 'open' : phase === 'after' ? 'ended' : 'notYet') : importAvailability(detail);
  const countOf = (userId: string) => detail.uploaderCounts.find((entry) => entry.userId === userId)?.count;
  const subscribed = data?.plan === 'subscription';
  // Set after the room's plan ended (subscription over, or refunded): photos are kept until then.
  const keptUntil = stillKept(data?.retentionUntil);
  const deletion = prepaid && data ? deletionNotice(data) : null;
  const manyMembers = (room.data?.memberCount ?? 0) > MAX_MEMBER_CHIPS;
  const picked = chosen && chosen.userId === uploaderId && uploaderId !== myId ? chosen : null;
  const earlier = embedded ? (gatherings.data?.gatherings ?? []).filter((item) => item.id !== detail.id) : [];
  // Not rounded down: the grid runs edge to edge, so the three tiles must fill the width exactly.
  const tileSize = gridWidth > 0 ? (gridWidth - GAP * (COLUMNS - 1)) / COLUMNS : 0;
  // Anything this user may save: the counts cover what is not loaded or filtered out here,
  // the loaded photos cover the user's own locked ones.
  const saveable = viewable.length > 0 || summary.used > summary.lockedCount;
  // More photos may still arrive.
  const stillOpen = prepaid ? phase !== 'after' : open;
  const selectedPhotos = selected ? viewable.filter((photo) => selected.has(photo.id)) : [];
  const allMine = selectedPhotos.length > 0 && selectedPhotos.every((photo) => photo.mine);
  const bar = albumBar({
    selecting: selected !== null,
    phase,
    open,
    used: summary.used,
    importOpen: importing === 'open',
  });
  const status = albumStatus(summary, { open, event: prepaid !== null });
  // Until the grid is measured and the first page is in.
  const loading = photos.isPending || tileSize === 0;

  function toggle(photo: Photo) {
    setSelected((current) => {
      const next = new Set(current ?? []);
      if (!next.delete(photo.id)) next.add(photo.id);
      return next;
    });
  }

  function save(targets: Photo[] | 'all') {
    setMenuOpen(false);
    saveMany(targets === 'all' ? { gatheringId: detail.id, stillOpen } : targets);
    setSelected(null);
  }

  function choose() {
    pickFiles(
      'library',
      (files) => {
        setSelection(detail.id, files);
        router.push(`/gatherings/${detail.id}/import`);
      },
      { videos: video !== undefined },
    );
  }

  // Own photos go one by one as before; with other people's among them, the creator's call
  // takes them in batches.
  async function removeSelected(targets: Photo[]) {
    setWorking('앨범에서 빼는 중이에요');
    let failed = 0;
    if (targets.every((photo) => photo.mine)) {
      for (const photo of targets) {
        try {
          await api.removePhoto(photo.id);
        } catch {
          failed += 1;
        }
      }
    } else {
      const result = await removeInBatches(
        targets.map((photo) => photo.id),
        (batch) => api.removeRoomPhotos(detail.roomId, batch),
        (done, total) => setWorking(`앨범에서 빼는 중이에요 ${done} / ${total}`),
      );
      failed = targets.length - result.done;
    }
    setWorking(null);
    setSelected(null);
    refreshRoom(queryClient, detail.roomId);
    if (failed > 0) Alert.alert(`${failed}장을 빼지 못했어요`, '잠시 뒤 다시 시도해 주세요.');
  }

  function confirmRemove() {
    if (working !== null) return;
    const count = selectedPhotos.length;
    const targets = selectedPhotos;
    Alert.alert(
      `${allMine ? '내 사진' : '사진'} ${count}장을 앨범에서 뺄까요?`,
      allMine
        ? '모두의 앨범에서 사라지고 되돌릴 수 없어요. 내 휴대폰에 저장한 사진은 그대로예요.'
        : '친구가 올린 사진도 모두의 앨범에서 사라지고 서버에서 지워져요. 되돌릴 수 없어요.',
      [
        { text: '취소', style: 'cancel' },
        { text: '앨범에서 빼기', style: 'destructive', onPress: () => void removeSelected(targets) },
      ],
    );
  }

  function renderTile({ item, index }: { item: GridTile; index: number }) {
    const size = { width: tileSize, height: tileSize };
    if (item.type === 'lock' || item.type === 'more') {
      return (
        <Pressable accessibilityRole="button" accessibilityLabel="잠긴 사진, 방 종류 보기" onPress={() => router.push(planStep)}>
          {item.type === 'lock' ? (
            <LockTile style={size} />
          ) : (
            <MoreTile count={item.count} label={`잠긴 사진 ${item.count}장 더`} style={size} />
          )}
        </Pressable>
      );
    }
    const { photo } = item;
    const isSelected = selected?.has(photo.id) ?? false;
    return (
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={`${
          photo.mediaType === 'video' ? `동영상 ${formatDuration(photo.durationMs ?? 0)}` : '사진'
        }, 하트 ${photo.heartCount}개${photo.mine ? ', 내 사진' : ''}`}
        accessibilityState={{ selected: isSelected }}
        onPress={() => (selected ? toggle(photo) : setViewerIndex(viewable.indexOf(photo)))}
        onLongPress={() => toggle(photo)}>
        <PhotoThumb index={index} photoId={photo.id} thumbUrl={photo.thumbUrl} style={size}>
          {photo.mediaType === 'video' && <VideoBadge durationMs={photo.durationMs} />}
          {photo.heartCount > 0 && (
            <View style={styles.hearts}>
              <Icon name="heart" size={11} color={colors.live} filled />
              <Text style={styles.heartCount}>{photo.heartCount}</Text>
            </View>
          )}
          {tileKind(photo) === 'mineLocked' && !selected && (
            <View style={[styles.mark, { backgroundColor: colors.nightVeil }]}>
              <Icon name="lock" size={12} color={colors.nightText} />
            </View>
          )}
          {selected && (
            <View style={[StyleSheet.absoluteFill, isSelected && { backgroundColor: 'rgba(255, 255, 255, 0.35)' }]}>
              <View
                style={[
                  styles.mark,
                  isSelected
                    ? { backgroundColor: colors.ink }
                    : { borderWidth: 1.5, borderColor: colors.nightText, backgroundColor: 'rgba(11, 11, 13, 0.18)' },
                ]}>
                {isSelected && <Icon name="check" size={13} color={colors.surface} strokeWidth={2} />}
              </View>
            </View>
          )}
        </PhotoThumb>
      </Pressable>
    );
  }

  const filters = (
    <View>
      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        contentContainerStyle={{ gap: 6, paddingHorizontal: GUTTER, paddingBottom: spacing.xs }}>
        <Chip
          icon="sort"
          label={sort === 'recent' ? '최신순' : '하트순'}
          onPress={() => setSort(sort === 'recent' ? 'hearts' : 'recent')}
        />
        <Chip label={`전체 ${summary.used}`} selected={!uploaderId} onPress={() => setUploaderId(undefined)} />
        {manyMembers ? (
          <>
            <Chip
              label={countOf(myId) === undefined ? '나' : `나 ${countOf(myId)}`}
              selected={uploaderId === myId}
              onPress={() => setUploaderId(myId)}
            />
            <Chip
              label={picked ? (picked.nickname ?? '새 친구') : '친구 고르기'}
              mark={picked?.isCreator ? '방 만든 사람' : undefined}
              selected={picked !== null}
              onPress={() => setPicking(true)}
            />
          </>
        ) : (
          members.map((member) => {
            const name = member.userId === myId ? '나' : (member.nickname ?? '새 친구');
            const count = countOf(member.userId);
            return (
              <Chip
                key={member.userId}
                label={count === undefined ? name : `${name} ${count}`}
                mark={member.isCreator ? '방 만든 사람' : undefined}
                selected={uploaderId === member.userId}
                onPress={() => setUploaderId(member.userId)}
              />
            );
          })
        )}
      </ScrollView>
    </View>
  );

  // A gathering filled while the room was subscribed can be past the limit with nothing
  // locked: what matters then is until when those photos are kept.
  const notices = summary.lockedCount > 0 ? (
    <Banner
      title={`무료 ${summary.limit}장을 넘었어요`}
      message={`${summary.lockedCount}장이 잠겨 있어요${lockExpiry ? ` · ${formatDate(lockExpiry)}부터 지워져요` : ''}`}
      action="전부 보기"
      onAction={() => router.push(planStep)}
    />
  ) : keptUntil ? (
    <Banner
      tone="neutral"
      title={`${dayOf(keptUntil)}까지 보관돼요`}
      message="무료 방으로 돌아왔어요. 그 뒤에는 무료 보관 규칙이 적용돼요"
      action="방 종류 보기"
      onAction={() => router.push(planStep)}
    />
  ) : summary.state === 'near' || summary.state === 'over' ? (
    <Banner
      tone="neutral"
      title={`${summary.state === 'near' ? '한도 임박' : '무료 한도를 넘었어요'} · ${summary.countLabel}`}
      message="한도를 넘은 사진은 친구들에게 잠겨 보여요"
      action="방 종류 보기"
      onAction={() => router.push(planStep)}
    />
  ) : subscribed ? (
    <Text style={[type.small, styles.line]}>구독 방이라 장수 제한 없이 계속 보관해요.</Text>
  ) : null;

  const eventHeader = prepaid && data && (
    <View>
      <EventHeader room={data} prepaid={prepaid} earlier={earlier} />
      {deletion && (
        <Banner
          title={`${dayOf(deletion.at)}부터 사진이 지워져요`}
          message={`사진 ${deletion.photoCount}장을 그 전에 내려받아 주세요`}
        />
      )}
      {filters}
    </View>
  );

  const grid = (
    <View style={{ flex: 1, marginTop: embedded ? 0 : spacing.sm }} onLayout={(event) => setGridWidth(event.nativeEvent.layout.width)}>
      <FlatList
        data={loading || photos.isError ? [] : tiles}
        ListHeaderComponent={
          inRoom ? (
            <>
              {inRoom.top}
              {eventHeader || filters}
            </>
          ) : undefined
        }
        initialNumToRender={12}
        windowSize={7}
        key={COLUMNS}
        numColumns={COLUMNS}
        keyExtractor={(item) => (item.type === 'photo' ? item.photo.id : item.key)}
        columnWrapperStyle={{ gap: GAP }}
        contentContainerStyle={{ gap: GAP, paddingBottom: spacing.xxl, flexGrow: 1 }}
        renderItem={renderTile}
        onEndReached={() => {
          if (photos.hasNextPage && !photos.isFetchingNextPage) void photos.fetchNextPage();
        }}
        onEndReachedThreshold={0.6}
        ListEmptyComponent={
          loading ? (
            <Loading />
          ) : photos.isError ? (
            <ErrorState message={errorMessage(photos.error)} onRetry={() => void photos.refetch()} />
          ) : (
            <EmptyState
              title={uploaderId ? '이 친구가 올린 사진이 없어요' : '아직 사진이 없어요'}
              message={
                uploaderId
                  ? undefined
                  : prepaid && phase === 'before'
                    ? `${dayOf(prepaid.uploadFrom)}부터 사진을 올릴 수 있어요.`
                    : adding
                      ? '사진을 찍거나 고르면 바로 여기에 모여요.'
                      : importing === 'ended'
                        ? '사진을 올릴 수 있는 기간이 끝났어요.'
                        : '휴대폰에 남은 사진이 있다면 골라서 올려 주세요.'
              }
            />
          )
        }
        ListFooterComponent={
          <>
            {photos.isFetchingNextPage ? (
              <ActivityIndicator size="small" color={colors.grey} style={{ margin: spacing.lg }} />
            ) : !loading && tiles.length > 0 ? (
              <Text style={[type.small, { paddingHorizontal: GUTTER, marginTop: spacing.md }]}>
                사진 왼쪽 아래 숫자는 친구들이 누른 하트 수예요.
              </Text>
            ) : null}
            {inRoom?.bottom}
          </>
        }
      />
    </View>
  );

  const body = (
    <>
      <View style={{ flex: 1 }}>
        {embedded ? (
          <View style={styles.status}>
            <View style={styles.statusText}>
              {status.live && <View aria-hidden style={styles.dot} />}
              <Text numberOfLines={2} style={[type.caption, { flexShrink: 1, color: colors.ink }]}>
                {status.text}
              </Text>
            </View>
            {selected ? (
              <Button title="취소" variant="text" size="sm" onPress={() => setSelected(null)} />
            ) : (
              <>
                {saveable && <Button title="전체 저장" icon="download" variant="text" size="sm" onPress={() => save('all')} />}
                <IconButton name="more" label="더 보기" strokeWidth={2.5} onPress={() => setMenuOpen(true)} />
              </>
            )}
          </View>
        ) : (
          <>
            {/* How full the gathering is while photos are still coming in, and saving the album. */}
            {(open || (saveable && !selected)) && (
              <View style={styles.tools}>
                {open && (
                  <View style={styles.live}>
                    <LiveMark />
                    <Text accessibilityLabel={`사진 ${summary.countLabel}`} style={type.caption}>
                      사진 {summary.countLabel}
                    </Text>
                  </View>
                )}
                {saveable && !selected && (
                  <Button
                    title="전체 저장"
                    icon="download"
                    variant="outline"
                    size="sm"
                    style={{ marginLeft: 'auto' }}
                    onPress={() => save('all')}
                  />
                )}
              </View>
            )}
            {filters}
            {notices}
          </>
        )}

        {/* The room screen shows everything that is still going up, not only this album's. */}
        <UploadNotice gatheringId={embedded ? undefined : detail.id} />
        {working && (
          <View accessibilityLiveRegion="polite" style={[styles.line, styles.working]}>
            <ActivityIndicator size="small" color={colors.grey} />
            <Text style={type.caption}>{working}</Text>
          </View>
        )}

        {grid}
      </View>

      {bar === 'select' ? (
        <View style={styles.bar}>
          <View style={{ flex: 1, minWidth: 0 }}>
            <Text style={type.bodyMedium}>
              {allMine ? '내 사진 ' : ''}
              {selectedPhotos.length}장 선택
            </Text>
            <Text numberOfLines={1} style={type.small}>
              {moderator ? '누구 사진이든 뺄 수 있어요' : '내가 찍은 사진만 뺄 수 있어요'}
            </Text>
          </View>
          <Button
            title="저장"
            variant="outline"
            size="md"
            style={{ paddingHorizontal: spacing.lg }}
            disabled={selectedPhotos.length === 0 || working !== null}
            onPress={() => save(selectedPhotos)}
          />
          <Button
            title="앨범에서 빼기"
            size="md"
            style={{ paddingHorizontal: spacing.lg }}
            disabled={(moderator ? selectedPhotos.length === 0 : !allMine) || working !== null}
            onPress={confirmRemove}
          />
        </View>
      ) : bar === 'upload' ? (
        <View style={styles.bar}>
          <PhotoActions gatheringId={detail.id} video={video} />
        </View>
      ) : bar === 'finished' ? (
        // A finished gathering: receiving its photos, and adding the ones still missing.
        <View style={[styles.bar, styles.stacked]}>
          {summary.used > 0 && (
            <View>
              <Text numberOfLines={1} style={type.bodyMedium}>
                사진 {summary.used}장 · 전부 원본
              </Text>
              <Text numberOfLines={1} style={type.small}>
                {summary.lockedCount > 0 ? '잠긴 친구 사진은 빼고 저장해요' : '내 휴대폰에 원본 그대로 저장해요'}
              </Text>
            </View>
          )}
          {importing === 'open' && <Button title="사진 고르기" icon="image" variant="outline" size="md" onPress={choose} />}
        </View>
      ) : null}
    </>
  );

  const sheets = (
    <>
      <Sheet
        visible={menuOpen}
        // The room screen has no other place for which gathering this is.
        title={embedded && !prepaid ? `${detail.name} · ${gatheringCaption(detail)}` : undefined}
        onClose={() => setMenuOpen(false)}>
        {embedded && !prepaid && <Text style={type.caption}>{formatTime(detail.startedAt)} 시작</Text>}
        <SheetItem
          title="사진 선택"
          icon="check"
          onPress={() => {
            setMenuOpen(false);
            setSelected(new Set());
          }}
        />
        <SheetItem
          title={prepaid ? '전체를 원본으로 저장' : '모임 전체를 원본으로 저장'}
          icon="download"
          onPress={() => save('all')}
        />
        {importing === 'open' && (
          <SheetItem
            title="사진 고르기"
            icon="image"
            onPress={() => {
              choose();
              setMenuOpen(false);
            }}
          />
        )}
        {importing === 'ended' && (
          <Text style={[type.caption, { paddingVertical: spacing.sm }]}>
            사진 올리기는 {!prepaid && detail.importDeadline ? `${formatDateTime(detail.importDeadline)}에 ` : ''}끝났어요.
          </Text>
        )}
        {embedded && open && !prepaid && (
          <SheetItem
            title={ending ? '모임을 끝내는 중이에요' : '모임 끝내기'}
            icon="close"
            onPress={() => {
              setMenuOpen(false);
              if (!ending) confirmEnd(detail);
            }}
          />
        )}
        {/* The room screen has the QR tab for this. */}
        {!embedded && roomId && room.data && <ShareRoomButton roomId={roomId} roomName={room.data.name} />}
      </Sheet>

      {manyMembers && (
        <MemberPicker
          visible={picking}
          roomId={detail.roomId}
          counts={detail.uploaderCounts}
          myId={myId}
          selected={uploaderId}
          onSelect={(member) => {
            setChosen(member);
            setUploaderId(member.userId);
            setPicking(false);
          }}
          onClose={() => setPicking(false)}
        />
      )}

      {viewerIndex !== null && viewable.length > 0 && (
        <PhotoViewer
          photos={viewable}
          initialIndex={Math.max(0, viewerIndex)}
          uploaders={detail.uploaderCounts}
          myId={myId}
          moderator={moderator}
          onClose={() => setViewerIndex(null)}
          onChanged={() => refreshRoom(queryClient, detail.roomId)}
        />
      )}
    </>
  );

  if (embedded) {
    return (
      <View style={{ flex: 1 }}>
        {body}
        {sheets}
      </View>
    );
  }
  return (
    <Screen>
      <Header
        title={detail.name}
        // An open gathering shows its count on the line below.
        subtitle={open ? gatheringCaption(detail) : `${gatheringCaption(detail)} · ${summary.used}장`}
        onBack={back}
        right={
          selected ? (
            <Button title="취소" variant="text" size="sm" onPress={() => setSelected(null)} />
          ) : (
            <View style={{ flexDirection: 'row', alignItems: 'center' }}>
              {open && (
                <Button title="모임 끝내기" variant="outline" size="sm" loading={ending} onPress={() => confirmEnd(detail)} />
              )}
              <IconButton name="more" label="더 보기" strokeWidth={2.5} onPress={() => setMenuOpen(true)} />
            </View>
          )
        }
      />
      {body}
      {sheets}
    </Screen>
  );
}

const styles = StyleSheet.create({
  hearts: {
    position: 'absolute',
    left: 6,
    bottom: 6,
    height: 20,
    paddingHorizontal: 7,
    borderRadius: 10,
    backgroundColor: colors.nightVeil,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 3,
  },
  heartCount: { fontFamily: font.medium, fontSize: 11, lineHeight: 16, color: colors.nightText },
  mark: {
    position: 'absolute',
    right: 6,
    top: 6,
    width: 22,
    height: 22,
    borderRadius: 11,
    alignItems: 'center',
    justifyContent: 'center',
  },
  line: { paddingHorizontal: GUTTER, paddingVertical: spacing.xs },
  tools: {
    paddingHorizontal: GUTTER,
    paddingVertical: spacing.xs,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
  },
  live: { flexDirection: 'row', alignItems: 'center', gap: spacing.md },
  status: {
    minHeight: 48,
    paddingLeft: GUTTER,
    paddingRight: spacing.sm,
    flexDirection: 'row',
    alignItems: 'center',
  },
  statusText: { flex: 1, minWidth: 0, flexDirection: 'row', alignItems: 'center', gap: 6 },
  dot: { width: 6, height: 6, borderRadius: 3, backgroundColor: colors.accent },
  stacked: { flexDirection: 'column', alignItems: 'stretch', gap: spacing.md },
  working: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 36 },
  bar: {
    backgroundColor: colors.surface,
    paddingHorizontal: GUTTER,
    paddingTop: spacing.md,
    paddingBottom: spacing.lg,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
    borderTopWidth: HAIRLINE,
    borderTopColor: colors.line,
  },
});
