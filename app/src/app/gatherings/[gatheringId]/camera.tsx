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
import { gatheringLabel } from '../../../gathering/label';
import { useEndGathering } from '../../../gathering/useEndGathering';
import { importAvailability } from '../../../importing/deadline';
import { updateAppSettings, useAppSettings } from '../../../settings/appSettings';
import { Alert } from '../../../ui/alert';
import { Button, ErrorState, IconButton, Loading, Screen } from '../../../ui/components';
import { Icon } from '../../../ui/Icon';
import { colors, font, HAIRLINE, radius, spacing, type } from '../../../ui/theme';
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
        <Button title="앨범 보기" variant="outlineLight" size="md" style={{ marginTop: spacing.md }} onPress={() => router.replace(`/gatherings/${detail.id}`)} />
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
            <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: colors.live }} />
            <Text numberOfLines={1} style={[type.small, { color: colors.nightMuted, flexShrink: 1 }]}>
              모임 중 · {gatheringLabel(detail)}
            </Text>
          </View>
        </View>
        <Pressable
          accessibilityRole="button"
          disabled={ending}
          onPress={() => confirmEnd(detail)}
          hitSlop={5}
          style={({ pressed }) => [styles.endButton, (pressed || ending) && { opacity: 0.5 }]}>
          <Text style={{ fontFamily: font.regular, fontSize: 13, letterSpacing: -0.1, color: colors.nightText }}>모임 끝내기</Text>
        </Pressable>
      </View>

      <View style={styles.finder}>
        <CameraPreview ref={camera} facing={facing} flash={flash} active={focused} onCapabilities={setCapabilities} />
        <View style={[styles.badge, { left: 12 }]}>
          <Text accessibilityLabel={`사진 ${summary.countLabel}`} style={styles.badgeStrong}>
            {summary.countLabel}
          </Text>
        </View>
        <View style={[styles.badge, { right: 12 }]}>
          <Text style={[type.small, { color: colors.nightText }]}>원본 화질</Text>
        </View>
        <View style={styles.toast}>
          {summary.state === 'over' ? (
            <Pressable
              accessibilityRole="button"
              onPress={() => router.push(`/paywall?roomId=${detail.roomId}&gatheringId=${detail.id}`)}
              style={styles.notice}>
              <Icon name="lock" size={16} color={colors.live} />
              <Text style={[type.caption, { flex: 1, color: colors.nightText }]}>
                한도를 넘은 사진은 친구들에게 잠겨 보여요 · 구독 보기
              </Text>
            </Pressable>
          ) : summary.state === 'near' ? (
            <View style={styles.notice}>
              <Icon name="alert" size={16} color={colors.live} />
              <Text style={[type.caption, { flex: 1, color: colors.nightText }]}>
                한도 임박 · 넘으면 친구들에게 잠겨 보여요
              </Text>
            </View>
          ) : null}
          {queueStatus.kind !== 'idle' ? (
            <UploadNotice dark gatheringId={detail.id} />
          ) : arrived > 0 ? (
            <View accessibilityLiveRegion="polite" style={styles.notice}>
              <Icon name="check" size={16} color={colors.nightText} />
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
            <Icon name="image" size={20} color={colors.nightMuted} />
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
          size={48}
          color={colors.nightText}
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
      style={({ pressed }) => [styles.optionTarget, pressed && { opacity: 0.5 }]}>
      <View style={[styles.option, active && { borderColor: colors.nightText }]}>
        {icon && <Icon name={icon} size={14} color={active ? colors.nightText : colors.nightMuted} />}
        <Text
          style={{
            fontFamily: active ? font.medium : font.regular,
            fontSize: 12,
            color: active ? colors.nightText : colors.nightMuted,
          }}>
          {label}
        </Text>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  closed: { alignItems: 'center', justifyContent: 'center', padding: spacing.huge, gap: spacing.md },
  header: {
    paddingLeft: spacing.sm,
    paddingRight: spacing.lg,
    paddingTop: spacing.xs,
    paddingBottom: spacing.sm,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.xs,
  },
  title: { fontFamily: font.medium, fontSize: 16, lineHeight: 22, letterSpacing: -0.3, color: colors.nightText },
  // A slim outlined pill inside a full-height touch target.
  endButton: {
    height: 34,
    paddingHorizontal: 14,
    borderRadius: radius.pill,
    borderWidth: HAIRLINE,
    borderColor: colors.nightLine,
    justifyContent: 'center',
  },
  // The viewfinder runs edge to edge.
  finder: { flex: 1, backgroundColor: colors.nightPanel, overflow: 'hidden' },
  badge: {
    position: 'absolute',
    top: 12,
    height: 28,
    justifyContent: 'center',
    backgroundColor: colors.nightVeil,
    borderRadius: radius.pill,
    paddingHorizontal: spacing.md,
  },
  badgeStrong: { fontFamily: font.medium, fontSize: 12, lineHeight: 18, color: colors.nightText },
  toast: { position: 'absolute', left: 12, right: 12, bottom: 12, gap: spacing.sm },
  notice: {
    backgroundColor: colors.nightVeil,
    borderRadius: radius.control,
    minHeight: 44,
    paddingVertical: spacing.sm,
    paddingHorizontal: 14,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
  },
  options: {
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.sm,
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'center',
    columnGap: spacing.sm,
  },
  optionTarget: { minHeight: 44, justifyContent: 'center' },
  option: {
    height: 30,
    paddingHorizontal: spacing.md,
    borderRadius: radius.pill,
    borderWidth: HAIRLINE,
    borderColor: colors.nightLine,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 5,
  },
  footer: {
    paddingHorizontal: 36,
    paddingTop: spacing.sm,
    paddingBottom: spacing.xxl,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  lastShot: {
    width: 48,
    height: 48,
    borderRadius: radius.photo,
    borderWidth: HAIRLINE,
    borderColor: colors.nightLine,
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
  },
  shutter: {
    width: 72,
    height: 72,
    borderRadius: 36,
    borderWidth: 1.5,
    borderColor: colors.nightText,
    padding: 5,
  },
  shutterCore: { flex: 1, borderRadius: 30, backgroundColor: colors.nightText },
});
