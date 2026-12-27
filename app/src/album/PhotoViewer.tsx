import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLayoutEffect, useRef, useState } from 'react';
import { FlatList, Modal, Pressable, StyleSheet, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { api } from '../api';
import { ApiError, errorMessage, isRoomClosed } from '../api/errors';
import type { HeartState, Photo, UploaderCount } from '../api/types';
import { uploaderOf } from '../room/members';
import { Alert } from '../ui/alert';
import { Avatar, IconButton, Sheet, SheetItem } from '../ui/components';
import { VideoBadge } from '../ui/PhotoThumb';
import { formatDateTime } from '../ui/format';
import { Icon } from '../ui/Icon';
import { colors, font, spacing, type } from '../ui/theme';
import { useBackToClose } from '../ui/useBackToClose';
import { saveMany } from './save';
import { forgetUrl, stableUrl } from './stableUrl';
import { VideoPlayer } from './VideoPlayer';
import { stayOn } from './viewerPosition';

// The chosen sentence is sent to the server as the report's reason, for the operator to read.
const REPORT_REASONS = [
  '불쾌하거나 부적절한 사진이에요',
  '올리면 안 되는 내 모습·정보가 있어요',
  '이 모임과 상관없는 사진이에요',
  '그 밖의 문제가 있어요',
];

type Props = {
  // Photos this user can open, in album order.
  photos: Photo[];
  initialIndex: number;
  // The gathering's uploaders, for their names.
  uploaders: UploaderCount[];
  myId: string;
  // The room's creator may take out anyone's photo.
  moderator: boolean;
  onClose: () => void;
  // Asks the album to reload (after a photo was removed, or a user was blocked).
  onChanged: () => void;
};

// Full-screen photo viewer: heart, save the original, remove my photo, report, block, and for
// the room's creator, remove someone else's photo.
export function PhotoViewer({ photos, initialIndex, uploaders, myId, moderator, onClose, onChanged }: Props) {
  const queryClient = useQueryClient();
  const [size, setSize] = useState({ width: 0, height: 0 });
  const { width, height } = size;
  // The photo on screen is followed by its id: the album's order changes under the viewer.
  const ids = photos.map((item) => item.id);
  const [view, setView] = useState(() => ({ ids, id: ids[Math.min(initialIndex, ids.length - 1)] }));
  if (ids.join() !== view.ids.join()) setView({ ids, id: ids[stayOn(view.ids, view.id, ids)] });
  const index = Math.max(0, ids.indexOf(view.id));
  const list = useRef<FlatList<Photo>>(null);
  const position = useRef(index);
  useLayoutEffect(() => {
    position.current = index;
  });
  // After the list or the size changed, put the same photo back on screen.
  const order = ids.join();
  useLayoutEffect(() => {
    if (width > 0) list.current?.scrollToOffset({ offset: position.current * width, animated: false });
  }, [order, width]);
  useBackToClose(true, onClose);
  // Heart changes made here, shown at once without waiting for the album to reload.
  const [hearts, setHearts] = useState<Record<string, HeartState>>({});
  // A menu belongs to the photo it was opened on.
  const [opened, setMenu] = useState<{ kind: 'more' | 'report'; photoId: string } | null>(null);

  const photo = photos[index];
  if (!photo) return null;
  const menu = opened?.photoId === photo.id ? opened.kind : null;

  const uploader = uploaderOf(uploaders, photo.uploaderId, myId);
  const uploaderName = uploader.name;
  const noun = photo.mediaType === 'video' ? '동영상' : '사진';
  const heart = hearts[photo.id] ?? { hearted: photo.hearted, heartCount: photo.heartCount };

  // Taken out meanwhile (by its uploader or the room's creator), or the room closed to us:
  // nothing to tell. The reload moves on to the neighbour.
  function failed(title: string, error: unknown) {
    if (isRoomClosed(error) || (error instanceof ApiError && error.code === 'NOT_FOUND')) onChanged();
    else Alert.alert(title, errorMessage(error));
  }

  async function toggleHeart() {
    const next = { hearted: !heart.hearted, heartCount: heart.heartCount + (heart.hearted ? -1 : 1) };
    setHearts((current) => ({ ...current, [photo.id]: next }));
    try {
      const saved = await api.setHeart(photo.id, next.hearted);
      setHearts((current) => ({ ...current, [photo.id]: saved }));
      void queryClient.invalidateQueries({ queryKey: ['photos', photo.gatheringId] });
    } catch (error) {
      setHearts((current) => ({ ...current, [photo.id]: heart }));
      failed('하트를 누르지 못했어요', error);
    }
  }

  function confirmRemove() {
    setMenu(null);
    Alert.alert(
      photo.mine
        ? `이 ${noun}을 앨범에서 뺄까요?`
        : `${uploaderName}님의 ${noun === '사진' ? '사진 1장을' : '동영상 1개를'} 뺄까요?`,
      photo.mine
        ? '모두의 앨범에서 사라지고 되돌릴 수 없어요. 내 휴대폰에 저장한 사진은 그대로예요.'
        : '모두의 앨범에서 사라지고 서버에서 지워져요. 되돌릴 수 없어요.',
      [
        { text: '취소', style: 'cancel' },
        {
          text: '앨범에서 빼기',
          style: 'destructive',
          onPress: async () => {
            try {
              await api.removePhoto(photo.id);
              onChanged();
              if (photos.length <= 1) onClose();
            } catch (error) {
              failed('빼지 못했어요', error);
            }
          },
        },
      ],
    );
  }

  async function report(reason: string) {
    setMenu(null);
    try {
      // Said in the operator's words for what was reported.
      await api.reportPhoto(photo.id, reason.replace('사진', noun));
      Alert.alert('신고했어요', '운영자가 확인할게요.');
    } catch (error) {
      failed('신고하지 못했어요', error);
    }
  }

  function confirmBlock() {
    setMenu(null);
    Alert.alert(`${uploaderName}님을 차단할까요?`, '이 친구가 올린 사진이 내 화면에서 보이지 않아요. 설정에서 다시 풀 수 있어요.', [
      { text: '취소', style: 'cancel' },
      {
        text: '차단하기',
        style: 'destructive',
        onPress: async () => {
          try {
            await api.setBlocked(photo.uploaderId, true);
            void queryClient.invalidateQueries({ queryKey: ['blocks'] });
            onChanged();
            onClose();
          } catch (error) {
            Alert.alert('차단하지 못했어요', errorMessage(error));
          }
        },
      },
    ]);
  }

  return (
    <Modal visible animationType="fade" onRequestClose={onClose}>
      <SafeAreaView style={styles.screen}>
        <View style={styles.top}>
          <IconButton name="close" label="닫기" color={colors.nightText} onPress={onClose} />
          <Avatar nickname={uploader.nickname} color={uploader.profileColor} size={28} />
          <View style={{ flex: 1, marginLeft: spacing.xs }}>
            <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
              <Text numberOfLines={1} style={[type.bodyMedium, { flexShrink: 1, fontSize: 14, lineHeight: 20 }, { color: colors.nightText }]}>
                {uploaderName}
              </Text>
              {/* Its own element: a nickname cannot pose as it. */}
              {uploader.isCreator && <Text style={[type.small, { color: colors.nightMuted }]}>방 만든 사람</Text>}
            </View>
            <Text numberOfLines={1} style={[type.small, { color: colors.nightMuted }]}>
              {formatDateTime(photo.takenAt)}
              {photo.locked ? ' · 친구들에게는 잠겨 보여요' : ''}
            </Text>
          </View>
          <Text style={[type.small, { color: colors.nightMuted, marginRight: spacing.md }]}>
            {index + 1} / {photos.length}
          </Text>
        </View>

        <View
          style={{ flex: 1 }}
          onLayout={(event) => {
            const { layout } = event.nativeEvent;
            setSize({ width: layout.width, height: layout.height });
          }}>
          {width > 0 && (
            <FlatList
              ref={list}
              data={photos}
              horizontal
              pagingEnabled
              keyExtractor={(item) => item.id}
              initialScrollIndex={index}
              getItemLayout={(_, itemIndex) => ({ length: width, offset: width * itemIndex, index: itemIndex })}
              showsHorizontalScrollIndicator={false}
              scrollEventThrottle={64}
              onScroll={(event) => {
                const id = ids[Math.round(event.nativeEvent.contentOffset.x / width)];
                if (id) setView((current) => ({ ...current, id }));
              }}
              windowSize={3}
              renderItem={({ item }) => {
                const key = `${item.id}:preview`;
                return (
                  <View style={{ width, height }}>
                    {item.mediaType === 'video' && item.id === photo.id ? (
                      <VideoPlayer
                        photo={item}
                        // The player says what went wrong; here only a video that is gone.
                        onGone={(error) => {
                          if (isRoomClosed(error) || (error instanceof ApiError && error.code === 'NOT_FOUND')) onChanged();
                        }}
                      />
                    ) : item.previewUrl && (
                      <Image
                        accessibilityLabel="사진"
                        source={{ uri: stableUrl(key, item.previewUrl), cacheKey: key }}
                        contentFit="contain"
                        onError={() => forgetUrl(key)}
                        style={StyleSheet.absoluteFill}
                      />
                    )}
                    {item.mediaType === 'video' && item.id !== photo.id && <VideoBadge durationMs={item.durationMs} />}
                  </View>
                );
              }}
            />
          )}
        </View>

        <View style={styles.bottom}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={heart.hearted ? '하트 취소' : '하트 누르기'}
            accessibilityState={{ selected: heart.hearted }}
            onPress={() => void toggleHeart()}
            style={styles.heart}>
            <Icon name="heart" size={22} color={heart.hearted ? colors.live : colors.nightText} filled={heart.hearted} />
            <Text style={{ fontFamily: font.regular, fontSize: 14, color: colors.nightText }}>{heart.heartCount}</Text>
          </Pressable>
          <View style={{ flex: 1 }} />
          <IconButton
            name="download"
            label="원본으로 저장"
            color={colors.nightText}
            onPress={() => saveMany([photo])}
          />
          {photo.mine ? (
            <IconButton
              name="trash"
              label="앨범에서 빼기"
              color={colors.nightText}
                onPress={confirmRemove}
            />
          ) : (
            <IconButton
              name="more"
              label="신고와 차단"
              color={colors.nightText}
                strokeWidth={2.5}
              onPress={() => setMenu({ kind: 'more', photoId: photo.id })}
            />
          )}
        </View>
      </SafeAreaView>

      <Sheet visible={menu === 'more'} onClose={() => setMenu(null)}>
        <SheetItem title={`이 ${noun} 신고하기`} icon="flag" onPress={() => setMenu({ kind: 'report', photoId: photo.id })} />
        <SheetItem title={`${uploaderName}님 차단하기`} icon="block" danger onPress={confirmBlock} />
        {moderator && <SheetItem title={`이 ${noun} 빼기`} icon="trash" danger onPress={confirmRemove} />}
      </Sheet>
      <Sheet visible={menu === 'report'} title="어떤 문제가 있나요?" onClose={() => setMenu(null)}>
        {REPORT_REASONS.map((reason) => (
          <SheetItem key={reason} title={reason} onPress={() => void report(reason)} />
        ))}
      </Sheet>
    </Modal>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.night },
  top: { minHeight: 52, paddingHorizontal: spacing.sm, flexDirection: 'row', alignItems: 'center', gap: spacing.sm },
  bottom: {
    paddingLeft: spacing.xl,
    paddingRight: spacing.md,
    paddingVertical: spacing.sm,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.xs,
  },
  heart: { minHeight: 44, minWidth: 56, flexDirection: 'row', alignItems: 'center', gap: spacing.sm },
});
