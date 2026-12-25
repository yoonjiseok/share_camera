import { File, Paths } from 'expo-file-system';
import { useEffect, useImperativeHandle, useRef } from 'react';
import { Linking, StyleSheet, Text, View } from 'react-native';
import {
  Camera,
  CommonResolutions,
  useCameraDevice,
  useCameraPermission,
  usePhotoOutput,
  type CameraRef,
} from 'react-native-vision-camera';

import { Button } from '../ui/components';
import { colors, spacing, type } from '../ui/theme';
import type { CameraPreviewProps } from './types';

// Capture settings: quality first, the largest resolution the device offers.
// 'native' keeps the phone's own photo format (HEIC on iPhone, JPEG on most Android phones).
const PHOTO_OPTIONS = {
  targetResolution: CommonResolutions.HIGHEST_4_3,
  containerFormat: 'native',
  quality: 0.95,
  qualityPrioritization: 'quality',
} as const;

const ZOOM_STEPS = [1, 2, 3];

// The app camera (react-native-vision-camera). The browser preview uses CameraPreview.web.tsx.
export function CameraPreview({ ref, facing, flash, active, onCapabilities }: CameraPreviewProps) {
  const camera = useRef<CameraRef>(null);
  const device = useCameraDevice(facing);
  const permission = useCameraPermission();
  const photoOutput = usePhotoOutput(PHOTO_OPTIONS);
  const hasFlash = device?.hasFlash ?? false;
  const minZoom = device?.minZoom ?? 1;
  const maxZoom = device?.maxZoom ?? 1;

  useEffect(() => {
    onCapabilities({
      hasFlash,
      zoomSteps: ZOOM_STEPS.filter((step) => step >= minZoom && step <= maxZoom),
    });
    // Report again only when the device changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [hasFlash, minZoom, maxZoom]);

  useImperativeHandle(
    ref,
    () => ({
      async capture() {
        // No `location` is passed, so the photo carries no GPS data.
        const photo = await photoOutput.capturePhotoToFile({ flashMode: hasFlash ? flash : 'off' }, {});
        const heic = photo.containerFormat === 'heic';
        // Move out of the temporary folder: the upload queue may need the file after a restart.
        const name = `capture-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;
        const target = new File(Paths.document, `${name}.${heic ? 'heic' : 'jpg'}`);
        new File(`file://${photo.filePath}`).move(target);
        return { uri: target.uri, mimeType: heic ? 'image/heic' : 'image/jpeg' };
      },
      setZoom(zoom) {
        void camera.current?.controller?.setZoom(zoom).catch(() => {});
      },
    }),
    [photoOutput, hasFlash, flash],
  );

  if (!permission.hasPermission) {
    return (
      <View style={styles.notice}>
        <Text style={[type.bodyMedium, styles.noticeText]}>카메라를 쓰려면 허용이 필요해요</Text>
        <Text style={[type.caption, styles.noticeText, { color: colors.nightMuted }]}>
          찍은 사진은 이 모임방에만 올라가요.
        </Text>
        <Button
          title={permission.canRequestPermission ? '카메라 허용하기' : '설정에서 허용하기'}
          variant="light"
          size="md"
          onPress={() =>
            permission.canRequestPermission ? void permission.requestPermission() : void Linking.openSettings()
          }
        />
      </View>
    );
  }
  if (!device) {
    return (
      <View style={styles.notice}>
        <Text style={[type.bodyMedium, styles.noticeText]}>쓸 수 있는 카메라를 찾지 못했어요</Text>
      </View>
    );
  }

  return (
    <Camera
      ref={camera}
      style={StyleSheet.absoluteFill}
      device={device}
      outputs={[photoOutput]}
      isActive={active}
      enableNativeZoomGesture
      enableNativeTapToFocusGesture
    />
  );
}

const styles = StyleSheet.create({
  notice: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.xxl, gap: spacing.md },
  noticeText: { color: colors.nightText, textAlign: 'center' },
});
