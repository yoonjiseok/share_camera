import { useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';

import { limitSummary } from '../../../album/limit';
import { ensureSavePermission, saveLocalFileToLibrary } from '../../../album/saveOriginal';
import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import { CameraPreview } from '../../../camera/CameraPreview';
import { createShutter } from '../../../camera/shutter';
import type { CameraCapabilities, CameraHandle, Captured, Facing, Flash } from '../../../camera/types';
import { OPEN_GATHERING_POLL_MS } from '../../../constants';
import { useEndGathering } from '../../../gathering/useEndGathering';
import { importAvailability } from '../../../importing/deadline';
import { updateAppSettings, useAppSettings } from '../../../settings/appSettings';
import { Alert } from '../../../ui/alert';
import { Button, ErrorState, IconButton, Loading, Screen } from '../../../ui/components';
import { Icon } from '../../../ui/Icon';
import { colors, font, radius, spacing, type } from '../../../ui/theme';
import { onPhotoUploaded, uploadQueue, useUploadQueue } from '../../../upload';
import { uploadStatus } from '../../../upload/status';
import { UploadNotice } from '../../../upload/UploadNotice';

const FLASH_ORDER: Flash[] = ['off', 'auto', 'on'];
const FLASH_LABELS: Record<Flash, string> = { off: '플래시 끔', auto: '플래시 자동', on: '플래시 켬' };

export default function CameraScreen() {
  const { gatheringId } = useLocalSearchParams<{ gatheringId: string }>();
  const router = useRouter();
  const focused = useIsFocused();
  const settings = useAppSettings();
  const { confirmEnd, ending } = useEndGathering();
  const camera = useRef<CameraHandle>(null);

  const [facing, setFacing] = useState<Facing>('back');
  const [flash, setFlash] = useState<Flash>('off');
  const [zoom, setZoom] = useState(1);
  const [capabilities, setCapabilities] = useState<CameraCapabilities>({ hasFlash: false, zoomSteps: [] });
  const [capturing, setCapturing] = useState(false);
  const [shutter] = useState(createShutter);
  const [lastShot, setLastShot] = useState<string | null>(null);
  // Photos of mine that reached the room while this screen was open.
  const [arrived, setArrived] = useState(0);

  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId),
    // Keeps the count and limit current while friends are shooting too.
    refetchInterval: focused ? OPEN_GATHERING_POLL_MS : false,
  });
  const roomId = gathering.data?.roomId;
  const room = useQuery({
    queryKey: ['room', roomId],
    queryFn: () => api.getRoom(roomId as string),
    enabled: roomId !== undefined,
  });
  const queueStatus = uploadStatus(useUploadQueue(), gatheringId);

  useEffect(
    // Counts photos that newly reached the room; one the room already had adds nothing.
    () => onPhotoUploaded((to, added) => to === gatheringId && added && setArrived((count) => count + 1)),
    [gatheringId],
  );

  // Ask once, up front, so saving to the library never delays a shot.
  const { saveToLibrary } = settings;
  useEffect(() => {
    if (!saveToLibrary) return;
    void ensureSavePermission().then((granted) => {
      if (!granted) void updateAppSettings({ saveToLibrary: false });
    });
  }, [saveToLibrary]);

  if (gathering.isPending) return <Loading dark />;
  if (gathering.isError) {
    return <ErrorState dark message={errorMessage(gathering.error)} onRetry={() => void gathering.refetch()} />;
  }

  const detail = gathering.data;
  const summary = limitSummary(detail);

  if (detail.status === 'closed') {
    return (
      <Screen tone="night" style={styles.closed}>
        <Text style={[type.heading, { color: colors.nightText }]}>모임이 끝났어요</Text>
        <Text style={[type.caption, { color: colors.nightMuted, textAlign: 'center' }]}>
          {importAvailability(detail) === 'ended'
            ? '이 모임의 사진은 앨범에서 볼 수 있어요.'
            : '기본 카메라로 찍은 사진은 앨범에서 가져올 수 있어요.'}
        </Text>
        {/* Photos taken before the end keep uploading; show what is still on its way. */}
        <View style={{ alignSelf: 'stretch' }}>
          <UploadNotice dark gatheringId={detail.id} />
        </View>
        <Button title="앨범 보기" variant="surface" size="md" onPress={() => router.replace(`/gatherings/${detail.id}`)} />
      </Screen>
    );
  }

  async function shoot() {
    let shot: Captured | undefined;
    try {
      // The shutter is busy only while the photo itself is taken, so quick shots in a row
      // are not lost to the saving and queueing below.
      shot = await shutter.press(async () => camera.current?.capture(), setCapturing);
    } catch (error) {
      // The browser preview rejects with "cancelled" when the file chooser is closed.
      if ((error as Error).message !== 'cancelled') {
        Alert.alert('사진을 찍지 못했어요', '다시 시도해 주세요.');
      }
      return;
    }
    if (!shot) return;
    const takenAt = new Date().toISOString();
    setLastShot(shot.uri);
    try {
      // Before queueing: the queue deletes the file once it is uploaded.
      if (saveToLibrary) await saveLocalFileToLibrary(shot.uri).catch(() => {});
      // Queued at once; the upload itself runs on its own and survives leaving this screen.
      await uploadQueue.enqueue({
        gatheringId: detail.id,
        source: 'camera',
        originalUri: shot.uri,
        mimeType: shot.mimeType,
        takenAt,
      });
    } catch {
      Alert.alert('사진을 올릴 준비를 하지 못했어요', '다시 찍어 주세요.');
    }
  }

  return (
    <Screen tone="night">
      <StatusBar style="light" />
      <View style={styles.header}>
        <IconButton name="back" label="뒤로" color={colors.nightText} onPress={() => router.back()} />
        <View style={{ flex: 1, minWidth: 0 }}>
          <Text accessibilityRole="header" numberOfLines={1} style={styles.title}>
            {room.data?.name ?? ''}
          </Text>
          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 6 }}>
            <View style={{ width: 8, height: 8, borderRadius: 4, backgroundColor: colors.live }} />
            <Text numberOfLines={1} style={[type.caption, { color: colors.nightMuted, flexShrink: 1 }]}>
              모임 중 · {detail.name}
            </Text>
          </View>
        </View>
        <Pressable
          accessibilityRole="button"
          disabled={ending}
          onPress={() => confirmEnd(detail)}
          style={({ pressed }) => [styles.endButton, (pressed || ending) && { opacity: 0.6 }]}>
          <Text style={{ fontFamily: font.medium, fontSize: 14, color: colors.nightText }}>모임 끝내기</Text>
        </Pressable>
      </View>

      <View style={styles.finder}>
        <CameraPreview ref={camera} facing={facing} flash={flash} active={focused} onCapabilities={setCapabilities} />
        <View style={[styles.badge, { left: 14 }]}>
          <Text accessibilityLabel={`사진 ${summary.countLabel}`} style={styles.badgeStrong}>
            {summary.countLabel}
          </Text>
        </View>
        <View style={[styles.badge, { right: 14 }]}>
          <Text style={[type.caption, { fontFamily: font.medium, color: colors.nightMuted }]}>원본 화질</Text>
        </View>
        <View style={styles.toast}>
          {summary.state === 'over' ? (
            <Pressable
              accessibilityRole="button"
              onPress={() => router.push(`/paywall?roomId=${detail.roomId}&gatheringId=${detail.id}`)}
              style={[styles.notice, { backgroundColor: colors.accent }]}>
              <Icon name="lock" size={18} color={colors.nightText} />
              <Text style={[type.caption, { flex: 1, color: colors.nightText }]}>
                한도를 넘은 사진은 친구들에게 잠겨 보여요 · 구독 보기
              </Text>
            </Pressable>
          ) : summary.state === 'near' ? (
            <View style={styles.notice}>
              <Icon name="alert" size={18} color={colors.live} />
              <Text style={[type.caption, { flex: 1, color: colors.nightText }]}>
                한도 임박 · 넘으면 친구들에게 잠겨 보여요
              </Text>
            </View>
          ) : null}
          {queueStatus.kind !== 'idle' ? (
            <UploadNotice dark gatheringId={detail.id} />
          ) : arrived > 0 ? (
            <View accessibilityLiveRegion="polite" style={styles.notice}>
              <Icon name="check" size={18} color={colors.success} strokeWidth={2.5} />
              <Text style={[type.caption, { flex: 1, color: colors.nightText }]}>
                방금 찍은 {arrived}장이 방에 올라갔어요
              </Text>
            </View>
          ) : null}
        </View>
      </View>

      <View style={styles.options}>
        {capabilities.hasFlash && (
          <Option
            label={FLASH_LABELS[flash]}
            icon="flash"
            active={flash !== 'off'}
            onPress={() => setFlash(FLASH_ORDER[(FLASH_ORDER.indexOf(flash) + 1) % FLASH_ORDER.length])}
          />
        )}
        {capabilities.zoomSteps.map((step) => (
          <Option
            key={step}
            label={`${step}x`}
            accessibilityLabel={`${step}배 줌`}
            active={zoom === step}
            onPress={() => {
              setZoom(step);
              camera.current?.setZoom(step);
            }}
          />
        ))}
        <Option
          label={saveToLibrary ? '사진첩에도 저장' : '사진첩 저장 끔'}
          icon="download"
          active={saveToLibrary}
          onPress={() => void updateAppSettings({ saveToLibrary: !saveToLibrary })}
        />
      </View>

      <View style={styles.footer}>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="앨범 보기"
          onPress={() => router.push(`/gatherings/${detail.id}`)}
          style={styles.lastShot}>
          {lastShot ? (
            <Image source={{ uri: lastShot }} contentFit="cover" style={StyleSheet.absoluteFill} />
          ) : (
            <Icon name="image" size={22} color={colors.nightText} />
          )}
        </Pressable>
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="사진 찍기"
          disabled={capturing}
          onPress={() => void shoot()}
          style={({ pressed }) => [styles.shutter, (pressed || capturing) && { opacity: 0.6 }]}>
          <View style={styles.shutterCore} />
        </Pressable>
        <IconButton
          name="flip"
          label="카메라 전환"
          size={52}
          color={colors.nightText}
          background={colors.nightButton}
          onPress={() => {
            setFacing(facing === 'back' ? 'front' : 'back');
            setZoom(1);
          }}
        />
      </View>
    </Screen>
  );
}

function Option({
  label,
  accessibilityLabel,
  icon,
  active,
  onPress,
}: {
  label: string;
  accessibilityLabel?: string;
  icon?: 'flash' | 'download';
  active: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? label}
      accessibilityState={{ selected: active }}
      onPress={onPress}
      style={[styles.option, active && { backgroundColor: colors.nightText }]}>
      {icon && <Icon name={icon} size={16} color={active ? colors.night : colors.nightMuted} />}
      <Text style={{ fontFamily: font.medium, fontSize: 13, color: active ? colors.night : colors.nightMuted }}>
        {label}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  closed: { alignItems: 'center', justifyContent: 'center', padding: 32, gap: spacing.md },
  header: {
    paddingHorizontal: spacing.md,
    paddingTop: spacing.md,
    paddingBottom: spacing.md,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
  },
  title: { fontFamily: font.bold, fontSize: 17, color: colors.nightText },
  endButton: {
    minHeight: 44,
    paddingHorizontal: spacing.lg,
    borderRadius: radius.pill,
    backgroundColor: colors.nightButton,
    justifyContent: 'center',
  },
  finder: {
    flex: 1,
    marginHorizontal: spacing.md,
    borderRadius: radius.xl,
    backgroundColor: colors.nightPanel,
    overflow: 'hidden',
  },
  badge: {
    position: 'absolute',
    top: 14,
    backgroundColor: colors.night,
    borderRadius: 16,
    paddingVertical: 6,
    paddingHorizontal: spacing.md,
  },
  badgeStrong: { fontFamily: font.bold, fontSize: 14, color: colors.nightText },
  toast: { position: 'absolute', left: 14, right: 14, bottom: 14, gap: spacing.sm },
  notice: {
    backgroundColor: colors.night,
    borderRadius: radius.lg,
    paddingVertical: 10,
    paddingHorizontal: 14,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
  },
  options: {
    paddingHorizontal: spacing.lg,
    paddingTop: 14,
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'center',
    gap: spacing.sm,
  },
  option: {
    minHeight: 44,
    paddingHorizontal: 14,
    borderRadius: radius.md,
    backgroundColor: colors.nightRaised,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  footer: {
    paddingHorizontal: 28,
    paddingTop: spacing.lg,
    paddingBottom: spacing.xxl,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  lastShot: {
    width: 52,
    height: 52,
    borderRadius: 12,
    borderWidth: 2,
    borderColor: colors.nightText,
    backgroundColor: colors.nightButton,
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
  },
  shutter: {
    width: 76,
    height: 76,
    borderRadius: 38,
    borderWidth: 4,
    borderColor: colors.nightText,
    padding: 4,
  },
  shutterCore: { flex: 1, borderRadius: 30, backgroundColor: colors.nightText },
});
