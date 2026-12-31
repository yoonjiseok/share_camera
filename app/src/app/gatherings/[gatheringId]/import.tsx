import { useQuery } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { ActivityIndicator, FlatList, Image, Pressable, StyleSheet, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage, isRoomClosed, isRoomDeleted } from '../../../api/errors';
import type { VideoState } from '../../../api/types';
import { importAvailability } from '../../../importing/deadline';
import { pickFiles } from '../../../importing/pickFiles';
import { dayOf, windowState } from '../../../plan/dates';
import { RoomClosed } from '../../../room/RoomClosed';
import { getSelection, previewProgress, setSelection, subscribeSelection } from '../../../importing/selection';
import { Button, EmptyState, ErrorState, Header, Loading, Screen } from '../../../ui/components';
import { formatDateTime } from '../../../ui/format';
import { Icon } from '../../../ui/Icon';
import { colors, GUTTER, HAIRLINE, PHOTO_GAP, spacing, tints, type } from '../../../ui/theme';
import { VideoBadge } from '../../../ui/PhotoThumb';
import { addVideos, waitingVideos } from '../../../upload/video/addVideos';
import { checkVideos, isVideoFile } from '../../../upload/video/caps';
import { probeVideo } from '../../../upload/video/probe';
import { addPhotos } from '../../../upload/addPhotos';
import { makeTile } from '../../../upload/thumbnails';

const COLUMNS = 3;
const GAP = PHOTO_GAP;

// "사진 고르기": nothing is uploaded before the user has seen the chosen photos and
// confirmed them.
export default function ChoosePhotosScreen() {
  const { gatheringId } = useLocalSearchParams<{ gatheringId: string }>();
  const router = useRouter();
  const files = useSyncExternalStore(subscribeSelection, () => getSelection(gatheringId), () => null);
  const [sending, setSending] = useState<{ done: number; total: number } | null>(null);

  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId),
  });

  const roomId = gathering.data?.roomId;
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId as string),
    enabled: roomId !== undefined,
  });

  if (isRoomClosed(gathering.error) || isRoomClosed(room.error)) {
    const deleted = isRoomDeleted(gathering.error) || isRoomDeleted(room.error);
    return <RoomClosed roomId={roomId} gatheringId={gatheringId} deleted={deleted} />;
  }
  if (gathering.isPending) return <Loading />;
  if (gathering.isError) {
    return <ErrorState message={errorMessage(gathering.error)} onRetry={() => void gathering.refetch()} />;
  }
  const detail = gathering.data;
  const prepaid = room.data?.prepaid;
  const event = prepaid?.eventGatheringId === detail.id;

  function toAlbum() {
    setSelection(detail.id, null);
    // Back to the album when it is underneath, otherwise open it (after "모임 끝내기").
    // The album of an event room, and of an open gathering, is the room screen itself.
    router.dismissTo(event || detail.status === 'open' ? `/rooms/${detail.roomId}` : `/gatherings/${detail.id}`);
  }

  // Videos go to the event gathering of a prepaid room. Undefined while the room is loading.
  const video = room.data && { ...room.data.video, allowed: room.data.video.allowed && event };
  const choose = () =>
    pickFiles('library', (picked) => setSelection(detail.id, picked), { videos: video?.allowed === true });
  const header = <Header title="사진 고르기" subtitle={detail.name} onBack={toAlbum} backIcon="close" />;

  // Outside an event room's upload period.
  if (event && prepaid && windowState(prepaid) === 'before' && !sending) {
    return (
      <Screen>
        {header}
        <EmptyState title="아직 올리기 전이에요" message={`${dayOf(prepaid.uploadFrom)}부터 올릴 수 있어요.`}>
          <Button title="앨범으로" variant="outline" size="md" style={{ marginTop: spacing.xl }} onPress={toAlbum} />
        </EmptyState>
      </Screen>
    );
  }

  // The server stops accepting uploads at the deadline; say so instead of letting them fail.
  if ((importAvailability(detail) === 'ended' || (event && prepaid && windowState(prepaid) === 'after')) && !sending) {
    return (
      <Screen>
        {header}
        <EmptyState
          title="올리기 기간이 끝났어요"
          message={
            detail.importDeadline
              ? `이 모임의 사진은 ${formatDateTime(detail.importDeadline)}까지 올릴 수 있었어요.`
              : undefined
          }>
          <Button title="앨범으로" variant="outline" size="md" style={{ marginTop: spacing.xl }} onPress={toAlbum} />
        </EmptyState>
      </Screen>
    );
  }

  async function send(chosen: File[]) {
    setSending({ done: 0, total: chosen.length });
    const photos = chosen.filter((file) => !isVideoFile(file));
    const videos = chosen.filter(isVideoFile);
    const total = chosen.length;
    if (photos.length > 0) await addPhotos(detail.id, photos, 'picker', (done) => setSending({ done, total }));
    if (videos.length > 0 && video) {
      await addVideos(detail.id, videos, 'picker', video, (done) => setSending({ done: photos.length + done, total }));
    }
    toAlbum();
  }

  if (sending) {
    return (
      <Screen>
        {header}
        <View accessibilityLiveRegion="polite" style={styles.center}>
          <ActivityIndicator size="small" color={colors.grey} />
          <Text style={type.body}>
            올릴 준비를 하고 있어요 {sending.done} / {sending.total}
          </Text>
        </View>
      </Screen>
    );
  }

  return (
    <Screen>
      {header}
      {files ? (
        // Keyed by the selection: choosing again starts over.
        <Confirm key={files.map((file) => `${file.name}:${file.size}`).join()} files={files} gatheringId={detail.id} video={video} onSend={send} onChoose={choose} />
      ) : (
        <>
          <View style={styles.intro}>
            <View style={{ gap: spacing.sm }}>
              <Text accessibilityRole="header" style={type.display}>
                휴대폰에 남은 사진도{'\n'}함께 모아요
              </Text>
              <Text style={[type.body, { color: colors.grey }]}>
                모임에서 찍은 사진을 골라 주세요.{'\n'}올리기 전에 한 번 더 확인할 수 있어요.
              </Text>
            </View>
            <View>
              {[
                '이미 올린 사진은 다시 올라가지 않아요',
                '위치 정보는 올리기 전에 지워요',
                '확인한 사진만 올라가요',
                ...(detail.importDeadline ? [`${formatDateTime(detail.importDeadline)}까지 올릴 수 있어요`] : []),
              ].map((line) => (
                <View key={line} style={styles.point}>
                  <Icon name="check" size={16} color={colors.grey} />
                  <Text style={[type.body, { fontSize: 14, flex: 1 }]}>{line}</Text>
                </View>
              ))}
            </View>
          </View>
          <View style={styles.footer}>
            <Button title="사진 고르기" onPress={choose} />
            <Button title="나중에 할게요" variant="text" size="sm" onPress={toAlbum} />
          </View>
        </>
      )}
    </Screen>
  );
}

function Confirm({
  files,
  gatheringId,
  video,
  onSend,
  onChoose,
}: {
  files: File[];
  gatheringId: string;
  video: VideoState | undefined;
  onSend: (files: File[]) => void;
  onChoose: () => void;
}) {
  const [removed, setRemoved] = useState<Set<number>>(new Set());
  // Small pictures, made one photo at a time. Null: this browser cannot open the file.
  const [tiles, setTiles] = useState<(string | null)[]>([]);
  const [gridWidth, setGridWidth] = useState(0);
  const [lengths, setLengths] = useState<Record<number, number>>({});

  useEffect(() => {
    let stopped = false;
    const made: string[] = [];
    void (async () => {
      for (const [index, file] of files.entries()) {
        let tile: string | null;
        if (isVideoFile(file)) {
          const probe = await probeVideo(file);
          tile = probe && !stopped ? URL.createObjectURL(probe.thumb) : null;
          if (probe && !stopped) setLengths((current) => ({ ...current, [index]: probe.durationMs }));
        } else tile = await makeTile(file);
        if (stopped) return tile ? URL.revokeObjectURL(tile) : undefined;
        if (tile) made.push(tile);
        setTiles((current) => {
          const next = current.slice();
          next[index] = tile;
          return next;
        });
      }
    })();
    return () => {
      stopped = true;
      made.forEach((url) => URL.revokeObjectURL(url));
    };
  }, [files]);

  const unreadable = (index: number) => tiles[index] === null;
  // Why a video cannot go; those above it in the list have their places first.
  const checked = files.flatMap((file, index) =>
    lengths[index] !== undefined && !removed.has(index) ? [{ index, size: file.size, durationMs: lengths[index] }] : [],
  );
  const reasons = video ? checkVideos(checked, video, waitingVideos(gatheringId)) : [];
  const blocked = new Map(checked.flatMap(({ index }, i) => (reasons[i] ? [[index, reasons[i]] as const] : [])));
  const chosen = files.filter((_, index) => !removed.has(index) && !unreadable(index) && !blocked.has(index));
  const videoCount = chosen.filter(isVideoFile).length;
  const photoCount = chosen.length - videoCount;
  const hasVideos = files.some(isVideoFile);
  const counted = [
    ...(photoCount > 0 || videoCount === 0 ? [`사진 ${photoCount}장`] : []),
    ...(videoCount > 0 ? [`동영상 ${videoCount}개`] : []),
  ].join(', ');
  const skipped = files.filter((_, index) => unreadable(index));
  // Nothing is sent before the user could see it.
  const previews = previewProgress(files.length, removed, tiles);
  const tileSize = gridWidth > 0 ? (gridWidth - GAP * (COLUMNS - 1)) / COLUMNS : 0;

  const toggle = (index: number) =>
    setRemoved((current) => {
      const next = new Set(current);
      if (!next.delete(index)) next.add(index);
      return next;
    });

  return (
    <>
      <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.sm, paddingBottom: spacing.lg, gap: 2 }}>
        <Text accessibilityRole="header" style={type.title}>
          {!hasVideos ? `${chosen.length}장을` : `${counted}${videoCount > 0 ? '를' : '을'}`} 올릴까요?
        </Text>
        <Text style={type.caption}>올리지 않을 {hasVideos ? '것은' : '사진은'} 눌러서 빼 주세요.</Text>
        {skipped.length > 0 && (
          <Text accessibilityLiveRegion="polite" style={[type.caption, { color: colors.ink }]}>
            이 브라우저에서 열 수 없어 올리지 않는 {hasVideos ? '파일' : '사진'}: {skipped.map((file) => file.name).join(', ')}
          </Text>
        )}
        {[...blocked].map(([index, reason]) => (
          <Text key={index} accessibilityLiveRegion="polite" style={[type.caption, { color: colors.ink }]}>
            {files[index].name}: {reason}
          </Text>
        ))}
      </View>
      <View style={{ flex: 1 }} onLayout={(event) => setGridWidth(event.nativeEvent.layout.width)}>
        {tileSize > 0 && (
          <FlatList
            data={files}
            extraData={[tiles, removed, blocked]}
            numColumns={COLUMNS}
            keyExtractor={(file, index) => `${index}-${file.name}`}
            columnWrapperStyle={{ gap: GAP }}
            contentContainerStyle={{ gap: GAP, paddingBottom: spacing.lg }}
            renderItem={({ item, index }) => {
              const broken = unreadable(index);
              const on = !removed.has(index) && !broken && !blocked.has(index);
              const kind = isVideoFile(item) ? '동영상' : '사진';
              return (
                <Pressable
                  accessibilityRole="checkbox"
                  accessibilityState={{ checked: on, disabled: broken }}
                  accessibilityLabel={`${kind}, ${item.name}${broken || blocked.has(index) ? ', 올릴 수 없음' : ''}`}
                  disabled={broken}
                  onPress={() => toggle(index)}
                  style={{ width: tileSize, height: tileSize, overflow: 'hidden', backgroundColor: tints[index % tints.length] }}>
                  {tiles[index] ? (
                    <Image
                      source={{ uri: tiles[index] }}
                      resizeMode="cover"
                      style={[StyleSheet.absoluteFill, { width: tileSize, height: tileSize }, !on && { opacity: 0.35 }]}
                    />
                  ) : (
                    broken && (
                      <View style={styles.broken}>
                        <Icon name="alert" size={16} color={colors.grey} />
                        <Text numberOfLines={2} style={[type.small, { textAlign: 'center' }]}>
                          {item.name}
                        </Text>
                      </View>
                    )
                  )}
                  {lengths[index] !== undefined && <VideoBadge durationMs={lengths[index]} />}
                  {!broken && (
                    <View style={[styles.check, on && { backgroundColor: colors.ink, borderColor: colors.ink }]}>
                      {on && <Icon name="check" size={13} color={colors.surface} strokeWidth={2} />}
                    </View>
                  )}
                </Pressable>
              );
            }}
          />
        )}
      </View>
      <View style={styles.footer}>
        <Button
          title={
            !previews.ready
              ? `${hasVideos ? '' : '사진을 '}불러오는 중… ${previews.done}/${previews.total}`
              : hasVideos
                ? `${counted} 올리기`
                : `${chosen.length}장 올리기`
          }
          // The videos' checks need the room's figures.
          disabled={!previews.ready || chosen.length === 0 || (hasVideos && !video)}
          onPress={() => onSend(chosen)}
        />
        <Button title="다시 고르기" variant="text" size="sm" onPress={onChoose} />
      </View>
    </>
  );
}

const styles = StyleSheet.create({
  intro: { flex: 1, paddingHorizontal: GUTTER, paddingTop: spacing.xxxl, gap: spacing.xxxl },
  point: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
    borderBottomWidth: HAIRLINE,
    borderBottomColor: colors.line,
  },
  footer: { paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.lg, gap: spacing.xs },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: spacing.md },
  check: {
    position: 'absolute',
    top: 6,
    right: 6,
    width: 22,
    height: 22,
    borderRadius: 11,
    borderWidth: 1.5,
    borderColor: colors.nightText,
    backgroundColor: 'rgba(11, 11, 13, 0.18)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  broken: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.sm, gap: spacing.xs },
});
