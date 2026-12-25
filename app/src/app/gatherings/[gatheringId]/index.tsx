import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useMemo, useState } from 'react';
import { ActivityIndicator, FlatList, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';

import { earliestLockExpiry, gridTiles, isViewable, limitSummary, tileKind, type GridTile } from '../../../album/limit';
import { PhotoViewer } from '../../../album/PhotoViewer';
import { saveAndTell } from '../../../album/savePhotos';
import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import type { Photo, PhotoSort } from '../../../api/types';
import { useAuth } from '../../../auth/AuthContext';
import { coveredBy } from '../../../billing/coverage';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { gatheringCaption } from '../../../gathering/label';
import { useEndGathering } from '../../../gathering/useEndGathering';
import { importAvailability } from '../../../importing/deadline';
import { Alert } from '../../../ui/alert';
import {
  Banner,
  Button,
  Chip,
  EmptyState,
  ErrorState,
  Header,
  IconButton,
  Loading,
  Screen,
  Sheet,
  SheetItem,
} from '../../../ui/components';
import { formatDate, formatDateTime } from '../../../ui/format';
import { Icon } from '../../../ui/Icon';
import { LockTile, MoreTile, PhotoThumb } from '../../../ui/PhotoThumb';
import { colors, font, GUTTER, HAIRLINE, PHOTO_GAP, spacing, type } from '../../../ui/theme';
import { useRefetchOnFocus } from '../../../ui/useRefetchOnFocus';
import { UploadNotice } from '../../../upload/UploadNotice';

const COLUMNS = 3;
const GAP = PHOTO_GAP;
const PAGE_SIZE = 60;

export default function AlbumScreen() {
  // `sort` is set by the gathering summary notification, which opens the album by hearts.
  const { gatheringId, sort: initialSort } = useLocalSearchParams<{ gatheringId: string; sort?: string }>();
  const router = useRouter();
  const queryClient = useQueryClient();
  const focused = useIsFocused();
  const { state } = useAuth();
  const myId = state.status === 'signedIn' ? state.user.id : '';
  const { confirmEnd } = useEndGathering();

  const [uploaderId, setUploaderId] = useState<string | undefined>();
  const [sort, setSort] = useState<PhotoSort>(initialSort === 'hearts' ? 'hearts' : 'recent');
  const [gridWidth, setGridWidth] = useState(0);
  const [selected, setSelected] = useState<Set<string> | null>(null);
  const [viewerIndex, setViewerIndex] = useState<number | null>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const [working, setWorking] = useState<string | null>(null);

  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId),
    // No websockets: while the gathering is open and this album is on screen, reload periodically.
    refetchInterval: (query) => (focused && query.state.data?.status === 'open' ? OPEN_GATHERING_POLL_MS : false),
  });
  const open = gathering.data?.status === 'open';
  const roomId = gathering.data?.roomId;
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId as string),
    enabled: roomId !== undefined,
  });
  // Who covers the room and until when its photos are kept. Extra information only.
  const coverage = useQuery({
    queryKey: ['coverage', roomId],
    queryFn: () => api.getRoomCoverage(roomId as string),
    enabled: roomId !== undefined,
  });
  const photos = useInfiniteQuery({
    queryKey: ['photos', gatheringId, { uploaderId, sort }],
    queryFn: ({ pageParam }) => api.listPhotos(gatheringId, { uploaderId, sort, cursor: pageParam, limit: PAGE_SIZE }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    refetchInterval: focused && open ? OPEN_GATHERING_POLL_MS : false,
  });

  const reload = () => {
    void gathering.refetch();
    void photos.refetch();
  };
  useRefetchOnFocus(reload);

  const all = useMemo(() => photos.data?.pages.flatMap((page) => page.photos) ?? [], [photos.data]);
  const viewable = useMemo(() => all.filter(isViewable), [all]);
  const tiles = useMemo(() => gridTiles(all), [all]);

  if (gathering.isPending) return <Loading />;
  if (gathering.isError) {
    return <ErrorState message={errorMessage(gathering.error)} onRetry={() => void gathering.refetch()} />;
  }

  const detail = gathering.data;
  const summary = limitSummary(detail);
  const members = room.data?.members ?? [];
  const lockExpiry = earliestLockExpiry(all);
  const paywall = `/paywall?roomId=${detail.roomId}&gatheringId=${detail.id}` as const;
  const importing = importAvailability(detail);
  const countOf = (userId: string) => detail.uploaderCounts.find((entry) => entry.userId === userId)?.count;
  const covered = coverage.data?.subscribed ?? false;
  // Set when the room stopped being a subscribed room: existing photos are kept until then.
  const keptUntil = !covered ? (coverage.data?.retentionUntil ?? null) : null;
  // Not rounded down: the grid runs edge to edge, so the three tiles must fill the width exactly.
  const tileSize = gridWidth > 0 ? (gridWidth - GAP * (COLUMNS - 1)) / COLUMNS : 0;
  const selectedPhotos = selected ? viewable.filter((photo) => selected.has(photo.id)) : [];
  const allMine = selectedPhotos.length > 0 && selectedPhotos.every((photo) => photo.mine);

  function toggle(photo: Photo) {
    setSelected((current) => {
      const next = new Set(current ?? []);
      if (!next.delete(photo.id)) next.add(photo.id);
      return next;
    });
  }

  async function save(targets: Photo[] | 'all') {
    setMenuOpen(false);
    const done = await saveAndTell(targets === 'all' ? { gatheringId: detail.id } : targets, setWorking);
    if (done) setSelected(null);
    setWorking(null);
  }

  function confirmRemove() {
    const count = selectedPhotos.length;
    Alert.alert(`내 사진 ${count}장을 앨범에서 뺄까요?`, '모두의 앨범에서 사라지고 되돌릴 수 없어요. 내 휴대폰에 저장한 사진은 그대로예요.', [
      { text: '취소', style: 'cancel' },
      {
        text: '앨범에서 빼기',
        style: 'destructive',
        onPress: async () => {
          setWorking('앨범에서 빼는 중이에요');
          let failed = 0;
          // Only photos the server marked as mine are sent; the server checks again.
          for (const photo of selectedPhotos.filter((item) => item.mine)) {
            try {
              await api.removePhoto(photo.id);
            } catch {
              failed += 1;
            }
          }
          setWorking(null);
          setSelected(null);
          void queryClient.invalidateQueries({ queryKey: ['photos', detail.id] });
          void queryClient.invalidateQueries({ queryKey: ['gathering', detail.id] });
          void queryClient.invalidateQueries({ queryKey: ['gatherings', detail.roomId] });
          if (failed > 0) Alert.alert(`${failed}장을 빼지 못했어요`, '잠시 뒤 다시 시도해 주세요.');
        },
      },
    ]);
  }

  function renderTile({ item, index }: { item: GridTile; index: number }) {
    const size = { width: tileSize, height: tileSize };
    if (item.type === 'lock' || item.type === 'more') {
      return (
        <Pressable accessibilityRole="button" accessibilityLabel="잠긴 사진, 구독 안내 보기" onPress={() => router.push(paywall)}>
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
        accessibilityLabel={`사진, 하트 ${photo.heartCount}개${photo.mine ? ', 내 사진' : ''}`}
        accessibilityState={{ selected: isSelected }}
        onPress={() => (selected ? toggle(photo) : setViewerIndex(viewable.indexOf(photo)))}
        onLongPress={() => toggle(photo)}>
        <PhotoThumb index={index} photoId={photo.id} thumbUrl={photo.thumbUrl} style={size}>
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

  return (
    <Screen>
      <Header
        title={detail.name}
        subtitle={`${gatheringCaption(detail)} · ${summary.used}장`}
        onBack={() => router.back()}
        right={
          selected ? (
            <Button title="취소" variant="text" size="sm" onPress={() => setSelected(null)} />
          ) : (
            <IconButton name="more" label="더 보기" strokeWidth={2.5} onPress={() => setMenuOpen(true)} />
          )
        }
      />

      <View style={{ flex: 1 }}>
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
            {members.map((member) => {
              const name = member.userId === myId ? '나' : (member.nickname ?? '새 친구');
              const count = countOf(member.userId);
              return (
                <Chip
                  key={member.userId}
                  label={count === undefined ? name : `${name} ${count}`}
                  selected={uploaderId === member.userId}
                  onPress={() => setUploaderId(member.userId)}
                />
              );
            })}
          </ScrollView>
        </View>

        {summary.state === 'over' ? (
          <Banner
            title={`무료 ${summary.limit}장을 넘었어요`}
            message={`${summary.lockedCount}장이 잠겨 있어요${lockExpiry ? ` · ${formatDate(lockExpiry)}부터 지워져요` : ''}`}
            action="전부 보기"
            onAction={() => router.push(paywall)}
          />
        ) : summary.state === 'near' ? (
          <Banner
            tone="neutral"
            title={`한도 임박 · ${summary.countLabel}`}
            message="한도를 넘은 사진은 친구들에게 잠겨 보여요"
            action="구독 보기"
            onAction={() => router.push(paywall)}
          />
        ) : keptUntil ? (
          <Banner
            tone="neutral"
            title={`${formatDate(keptUntil)}까지 보관돼요`}
            message="지금은 구독 방이 아니에요. 그 뒤에는 무료 보관 규칙이 적용돼요"
            action="구독 보기"
            onAction={() => router.push(paywall)}
          />
        ) : covered && coverage.data ? (
          <Text style={[type.small, styles.line]}>
            {coveredBy(coverage.data, members, myId)}으로 장수 제한 없이 계속 보관하는 방이에요.
          </Text>
        ) : null}

        <UploadNotice gatheringId={detail.id} />
        {working && (
          <View accessibilityLiveRegion="polite" style={[styles.line, styles.working]}>
            <ActivityIndicator size="small" color={colors.grey} />
            <Text style={type.caption}>{working}</Text>
          </View>
        )}

        <View style={{ flex: 1, marginTop: spacing.sm }} onLayout={(event) => setGridWidth(event.nativeEvent.layout.width)}>
          {photos.isPending || tileSize === 0 ? (
            <Loading />
          ) : photos.isError ? (
            <ErrorState message={errorMessage(photos.error)} onRetry={() => void photos.refetch()} />
          ) : (
            <FlatList
              data={tiles}
              key={COLUMNS}
              numColumns={COLUMNS}
              keyExtractor={(item) => (item.type === 'photo' ? item.photo.id : item.key)}
              columnWrapperStyle={{ gap: GAP }}
              contentContainerStyle={{ gap: GAP, paddingBottom: spacing.xxl, flexGrow: 1 }}
              renderItem={renderTile}
              refreshing={photos.isRefetching && !photos.isFetchingNextPage && !open}
              onRefresh={reload}
              onEndReached={() => {
                if (photos.hasNextPage && !photos.isFetchingNextPage) void photos.fetchNextPage();
              }}
              onEndReachedThreshold={0.6}
              ListEmptyComponent={
                <EmptyState
                  title={uploaderId ? '이 친구가 올린 사진이 없어요' : '아직 사진이 없어요'}
                  message={
                    uploaderId
                      ? undefined
                      : open
                        ? '카메라로 찍으면 바로 여기에 모여요.'
                        : importing === 'ended'
                          ? '모임 사진을 가져올 수 있는 기간이 끝났어요.'
                          : '기본 카메라로 찍은 사진이 있다면 가져와 보세요.'
                  }>
                  {!uploaderId && importing === 'open' && (
                    <Button
                      title="모임 사진 가져오기"
                      variant="outline"
                      size="md"
                      style={{ marginTop: spacing.xl }}
                      onPress={() => router.push(`/gatherings/${detail.id}/import`)}
                    />
                  )}
                </EmptyState>
              }
              ListFooterComponent={
                photos.isFetchingNextPage ? (
                  <ActivityIndicator size="small" color={colors.grey} style={{ margin: spacing.lg }} />
                ) : tiles.length > 0 ? (
                  <Text style={[type.small, { paddingHorizontal: GUTTER, marginTop: spacing.md }]}>
                    사진 왼쪽 아래 숫자는 친구들이 누른 하트 수예요.
                  </Text>
                ) : undefined
              }
            />
          )}
        </View>
      </View>

      {selected ? (
        <View style={styles.bar}>
          <View style={{ flex: 1, minWidth: 0 }}>
            <Text style={type.bodyMedium}>
              {allMine ? '내 사진 ' : ''}
              {selectedPhotos.length}장 선택
            </Text>
            <Text numberOfLines={1} style={type.small}>
              내가 찍은 사진만 뺄 수 있어요
            </Text>
          </View>
          <Button
            title="저장"
            variant="outline"
            size="md"
            style={{ paddingHorizontal: spacing.lg }}
            disabled={selectedPhotos.length === 0 || working !== null}
            onPress={() => void save(selectedPhotos)}
          />
          <Button
            title="앨범에서 빼기"
            size="md"
            style={{ paddingHorizontal: spacing.lg }}
            disabled={!allMine || working !== null}
            onPress={confirmRemove}
          />
        </View>
      ) : open ? (
        <View style={styles.bar}>
          <Button
            title="카메라 열기"
            icon="camera"
            style={{ flex: 1 }}
            onPress={() => router.push(`/gatherings/${detail.id}/camera`)}
          />
        </View>
      ) : summary.used > 0 ? (
        // A finished gathering: receiving its photos is the one thing left to do.
        <View style={styles.bar}>
          <View style={{ flex: 1, minWidth: 0 }}>
            <Text numberOfLines={1} style={type.bodyMedium}>
              사진 {summary.used}장 · 전부 원본
            </Text>
            <Text numberOfLines={1} style={type.small}>
              {summary.lockedCount > 0 ? '잠긴 친구 사진은 빼고 저장해요' : '내 휴대폰에 원본 그대로 저장해요'}
            </Text>
          </View>
          <Button
            title="전체 저장"
            icon="download"
            size="md"
            loading={working !== null}
            onPress={() => void save('all')}
          />
        </View>
      ) : null}

      <Sheet visible={menuOpen} onClose={() => setMenuOpen(false)}>
        <SheetItem
          title="사진 선택"
          icon="check"
          onPress={() => {
            setMenuOpen(false);
            setSelected(new Set());
          }}
        />
        <SheetItem title="모임 전체를 원본으로 저장" icon="download" onPress={() => void save('all')} />
        {importing === 'open' && (
          <SheetItem
            title="모임 사진 가져오기"
            icon="image"
            onPress={() => {
              setMenuOpen(false);
              router.push(`/gatherings/${detail.id}/import`);
            }}
          />
        )}
        {importing === 'ended' && (
          <Text style={[type.caption, { paddingVertical: spacing.sm }]}>
            모임 사진 가져오기는{' '}
            {detail.importDeadline ? `${formatDateTime(detail.importDeadline)}에 ` : ''}끝났어요. 모임이 끝난 뒤 정해진
            기간에만 가져올 수 있어요.
          </Text>
        )}
        {open && (
          <SheetItem
            title="모임 끝내기"
            icon="close"
            onPress={() => {
              setMenuOpen(false);
              confirmEnd(detail);
            }}
          />
        )}
      </Sheet>

      {viewerIndex !== null && viewable.length > 0 && (
        <PhotoViewer
          photos={viewable}
          initialIndex={Math.max(0, viewerIndex)}
          members={members}
          myId={myId}
          onClose={() => setViewerIndex(null)}
          onChanged={() => {
            void queryClient.invalidateQueries({ queryKey: ['photos', detail.id] });
            void queryClient.invalidateQueries({ queryKey: ['gathering', detail.id] });
          }}
        />
      )}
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
  working: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm, minHeight: 36 },
  bar: {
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
