import { useQueryClient } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useState } from 'react';
import { FlatList, Modal, Pressable, StyleSheet, Text, View } from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { HeartState, Member, Photo } from '../api/types';
import { Alert } from '../ui/alert';
import { Avatar, IconButton, Sheet, SheetItem } from '../ui/components';
import { formatDateTime } from '../ui/format';
import { Icon } from '../ui/Icon';
import { colors, font, spacing, type } from '../ui/theme';
import { savePhotos } from './savePhotos';
import { forgetUrl, stableUrl } from './stableUrl';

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
  members: Member[];
  myId: string;
  onClose: () => void;
  // Asks the album to reload (after a photo was removed, or a user was blocked).
  onChanged: () => void;
};

// Full-screen photo viewer: heart, save the original, remove my photo, report, block.
export function PhotoViewer({ photos, initialIndex, members, myId, onClose, onChanged }: Props) {
  const queryClient = useQueryClient();
  const [size, setSize] = useState({ width: 0, height: 0 });
  const { width, height } = size;
  const [index, setIndex] = useState(initialIndex);
  // Heart changes made here, shown at once without waiting for the album to reload.
  const [hearts, setHearts] = useState<Record<string, HeartState>>({});
  const [menu, setMenu] = useState<'more' | 'report' | null>(null);
  const [busy, setBusy] = useState(false);

  const photo = photos[Math.min(index, photos.length - 1)];
  if (!photo) return null;

  const uploader = members.find((member) => member.userId === photo.uploaderId);
  const uploaderName = photo.uploaderId === myId ? '나' : (uploader?.nickname ?? '나간 친구');
  const heart = hearts[photo.id] ?? { hearted: photo.hearted, heartCount: photo.heartCount };

  async function toggleHeart() {
    const next = { hearted: !heart.hearted, heartCount: heart.heartCount + (heart.hearted ? -1 : 1) };
    setHearts((current) => ({ ...current, [photo.id]: next }));
    try {
      const saved = await api.setHeart(photo.id, next.hearted);
      setHearts((current) => ({ ...current, [photo.id]: saved }));
      void queryClient.invalidateQueries({ queryKey: ['photos', photo.gatheringId] });
    } catch (error) {
      setHearts((current) => ({ ...current, [photo.id]: heart }));
      Alert.alert('하트를 누르지 못했어요', errorMessage(error));
    }
  }

  async function save() {
    if (busy) return;
    setBusy(true);
    try {
      const result = await savePhotos([photo]);
      if (result.denied) Alert.alert('저장할 수 없어요', '설정에서 사진 추가를 허용해 주세요.');
      else if (result.failed) Alert.alert('저장하지 못했어요', '잠시 뒤 다시 시도해 주세요.');
      else Alert.alert('원본으로 저장했어요');
    } catch (error) {
      Alert.alert('저장하지 못했어요', errorMessage(error));
    } finally {
      setBusy(false);
    }
  }

  function confirmRemove() {
    Alert.alert('이 사진을 앨범에서 뺄까요?', '모두의 앨범에서 사라지고 되돌릴 수 없어요. 내 휴대폰에 저장한 사진은 그대로예요.', [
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
            Alert.alert('빼지 못했어요', errorMessage(error));
          }
        },
      },
    ]);
  }

  async function report(reason: string) {
    setMenu(null);
    try {
      await api.reportPhoto(photo.id, reason);
      Alert.alert('신고했어요', '운영자가 확인할게요.');
    } catch (error) {
      Alert.alert('신고하지 못했어요', errorMessage(error));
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
          <Avatar nickname={uploader?.nickname ?? null} color={uploader?.profileColor ?? null} />
          <View style={{ flex: 1 }}>
            <Text numberOfLines={1} style={[type.bodyBold, { color: colors.nightText }]}>
              {uploaderName}
            </Text>
            <Text numberOfLines={1} style={[type.small, { color: colors.nightMuted }]}>
              {formatDateTime(photo.takenAt)}
              {photo.locked ? ' · 친구들에게는 잠겨 보여요' : ''}
            </Text>
          </View>
          <Text style={[type.small, { color: colors.nightMuted, marginRight: spacing.sm }]}>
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
              data={photos}
              horizontal
              pagingEnabled
              keyExtractor={(item) => item.id}
              initialScrollIndex={Math.min(initialIndex, photos.length - 1)}
              getItemLayout={(_, itemIndex) => ({ length: width, offset: width * itemIndex, index: itemIndex })}
              showsHorizontalScrollIndicator={false}
              scrollEventThrottle={64}
              onScroll={(event) => setIndex(Math.round(event.nativeEvent.contentOffset.x / width))}
              windowSize={3}
              renderItem={({ item }) => {
                const key = `${item.id}:preview`;
                return (
                  <View style={{ width, height }}>
                    {item.previewUrl && (
                      <Image
                        accessibilityLabel="사진"
                        source={{ uri: stableUrl(key, item.previewUrl), cacheKey: key }}
                        contentFit="contain"
                        onError={() => forgetUrl(key)}
                        style={StyleSheet.absoluteFill}
                      />
                    )}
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
            <Icon name="heart" color={heart.hearted ? colors.live : colors.nightText} filled={heart.hearted} />
            <Text style={{ fontFamily: font.bold, fontSize: 15, color: colors.nightText }}>{heart.heartCount}</Text>
          </Pressable>
          <View style={{ flex: 1 }} />
          <IconButton
            name="download"
            label="원본으로 저장"
            color={colors.nightText}
            background={colors.nightButton}
            disabled={busy}
            onPress={() => void save()}
          />
          {photo.mine ? (
            <IconButton
              name="trash"
              label="앨범에서 빼기"
              color={colors.nightText}
              background={colors.nightButton}
              onPress={confirmRemove}
            />
          ) : (
            <IconButton
              name="more"
              label="신고와 차단"
              color={colors.nightText}
              background={colors.nightButton}
              strokeWidth={3}
              onPress={() => setMenu('more')}
            />
          )}
        </View>
      </SafeAreaView>

      <Sheet visible={menu === 'more'} onClose={() => setMenu(null)}>
        <SheetItem title="이 사진 신고하기" icon="flag" onPress={() => setMenu('report')} />
        <SheetItem title={`${uploaderName}님 차단하기`} icon="block" danger onPress={confirmBlock} />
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
  top: { minHeight: 56, paddingHorizontal: spacing.md, flexDirection: 'row', alignItems: 'center', gap: spacing.sm },
  bottom: {
    paddingHorizontal: spacing.xl,
    paddingVertical: spacing.md,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
  },
  heart: {
    minHeight: 44,
    minWidth: 72,
    paddingHorizontal: 14,
    borderRadius: 22,
    backgroundColor: colors.nightButton,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: spacing.sm,
  },
});
