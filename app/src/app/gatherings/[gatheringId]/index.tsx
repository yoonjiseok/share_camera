import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useMemo, useState } from 'react';
import { ActivityIndicator, FlatList, Pressable, ScrollView, Text, View } from 'react-native';

import { earliestLockExpiry, gridTiles, isViewable, limitSummary, tileKind, type GridTile } from '../../../album/limit';
import { PhotoViewer } from '../../../album/PhotoViewer';
import { loadAllPhotos, savePhotos } from '../../../album/savePhotos';
import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import type { Photo, PhotoSort } from '../../../api/types';
import { useAuth } from '../../../auth/AuthContext';
import { coveredBy } from '../../../billing/coverage';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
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
import { colors, font, radius, spacing, type } from '../../../ui/theme';
import { useRefetchOnFocus } from '../../../ui/useRefetchOnFocus';
import { UploadNotice } from '../../../upload/UploadNotice';

const COLUMNS = 4;
const GAP = 6;
const PAGE_SIZE = 60;

export default function AlbumScreen() {
  const { gatheringId } = useLocalSearchParams<{ gatheringId: string }>();
  const router = useRouter();
  const queryClient = useQueryClient();
  const focused = useIsFocused();
  const { state } = useAuth();
  const myId = state.status === 'signedIn' ? state.user.id : '';
  const { confirmEnd } = useEndGathering();

  const [uploaderId, setUploaderId] = useState<string | undefined>();
  const [sort, setSort] = useState<PhotoSort>('recent');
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
  const tileSize = gridWidth > 0 ? Math.floor((gridWidth - GAP * (COLUMNS - 1)) / COLUMNS) : 0;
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
    setWorking('저장할 사진을 준비하고 있어요');
    try {
      const list = targets === 'all' ? await loadAllPhotos(detail.id) : targets;
      const result = await savePhotos(list, (done, total) => setWorking(`원본 저장 중 ${done} / ${total}`));
      if (result.denied) Alert.alert('저장할 수 없어요', '설정에서 사진 추가를 허용해 주세요.');
      else if (result.saved === 0 && result.failed === 0) Alert.alert('저장할 사진이 없어요');
      else if (result.failed > 0) {
        Alert.alert(`${result.saved}장을 저장했어요`, `${result.failed}장은 저장하지 못했어요. 다시 시도해 주세요.`);
      } else Alert.alert(`${result.saved}장을 원본으로 저장했어요`);
      setSelected(null);
    } catch (error) {
      Alert.alert('저장하지 못했어요', errorMessage(error));
    } finally {
      setWorking(null);
    }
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
            <View
              style={{
                position: 'absolute',
                left: 6,
                bottom: 6,
                backgroundColor: colors.ink,
                borderRadius: 10,
                paddingHorizontal: 7,
                paddingVertical: 1,
              }}>
              <Text style={{ fontFamily: font.bold, fontSize: 12, lineHeight: 17, color: colors.surface }}>
                {photo.heartCount}
              </Text>
            </View>
          )}
          {tileKind(photo) === 'mineLocked' && !isSelected && (
            <View
              style={{
                position: 'absolute',
                right: 6,
                top: 6,
                width: 22,
                height: 22,
                borderRadius: 11,
                backgroundColor: colors.lockTile,
                alignItems: 'center',
                justifyContent: 'center',
              }}>
              <Icon name="lock" size={13} color={colors.surface} />
            </View>
          )}
          {isSelected && (
            <View
              style={{
                position: 'absolute',
                top: 0,
                left: 0,
                right: 0,
                bottom: 0,
                borderRadius: radius.tile,
                borderWidth: 3,
                borderColor: colors.accent,
                alignItems: 'flex-end',
                padding: 3,
              }}>
              <View
                style={{
                  width: 22,
                  height: 22,
                  borderRadius: 11,
                  backgroundColor: colors.accent,
                  alignItems: 'center',
                  justifyContent: 'center',
                }}>
                <Icon name="check" size={14} color={colors.surface} strokeWidth={3} />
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
        subtitle={`${room.data?.name ?? formatDate(detail.startedAt)} · ${summary.used}장 · 전부 원본`}
        onBack={() => router.back()}
        right={
          selected ? (
            <Button title="취소" variant="text" size="sm" onPress={() => setSelected(null)} />
          ) : (
            <IconButton name="more" label="더 보기" strokeWidth={3} onPress={() => setMenuOpen(true)} />
          )
        }
      />

      <View style={{ flex: 1, paddingHorizontal: spacing.lg, gap: spacing.md }}>
        <View>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ gap: 6, paddingVertical: 4 }}>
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
          <Text style={type.small}>
            {coveredBy(coverage.data, members, myId)}으로 장수 제한 없이 계속 보관하는 방이에요.
          </Text>
        ) : null}

        <UploadNotice gatheringId={detail.id} />
        {working && (
          <View accessibilityLiveRegion="polite" style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
            <ActivityIndicator size="small" color={colors.ink} />
            <Text style={type.caption}>{working}</Text>
          </View>
        )}

        <View style={{ flex: 1 }} onLayout={(event) => setGridWidth(event.nativeEvent.layout.width)}>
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
              contentContainerStyle={{ gap: GAP, paddingBottom: spacing.lg, flexGrow: 1 }}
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
                      variant="dark"
                      size="md"
                      style={{ marginTop: spacing.lg }}
                      onPress={() => router.push(`/gatherings/${detail.id}/import`)}
                    />
                  )}
                </EmptyState>
              }
              ListFooterComponent={
                photos.isFetchingNextPage ? (
                  <ActivityIndicator color={colors.accent} style={{ margin: spacing.lg }} />
                ) : tiles.length > 0 ? (
                  <Text style={[type.small, { marginTop: spacing.xs }]}>
                    사진 왼쪽 아래 숫자는 친구들이 누른 하트 수예요.
                  </Text>
                ) : undefined
              }
            />
          )}
        </View>
      </View>

      {selected ? (
        <View
          style={{
            marginHorizontal: spacing.lg,
            marginBottom: spacing.lg,
            backgroundColor: colors.surface,
            borderRadius: radius.card,
            padding: spacing.md,
            paddingLeft: spacing.lg,
            flexDirection: 'row',
            alignItems: 'center',
            gap: spacing.sm,
          }}>
          <View style={{ flex: 1, minWidth: 0 }}>
            <Text style={type.bodyBold}>
              {allMine ? '내 사진 ' : ''}
              {selectedPhotos.length}장 선택
            </Text>
            <Text style={type.small}>내가 찍은 사진만 뺄 수 있어요</Text>
          </View>
          <Button
            title="저장"
            variant="outline"
            size="md"
            style={{ paddingHorizontal: 14 }}
            disabled={selectedPhotos.length === 0 || working !== null}
            onPress={() => void save(selectedPhotos)}
          />
          <Button
            title="앨범에서 빼기"
            variant="dark"
            size="md"
            style={{ paddingHorizontal: 14, borderRadius: radius.md }}
            disabled={!allMine || working !== null}
            onPress={confirmRemove}
          />
        </View>
      ) : open ? (
        <View style={{ paddingHorizontal: spacing.lg, paddingBottom: spacing.lg, paddingTop: spacing.sm }}>
          <Button title="카메라 열기" icon="camera" onPress={() => router.push(`/gatherings/${detail.id}/camera`)} />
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
