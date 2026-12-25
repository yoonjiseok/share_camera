import { useEffect, useImperativeHandle, useRef, useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';

import { colors, spacing, type } from '../ui/theme';
import type { CameraPreviewProps, Captured } from './types';

// Browser preview only: the webcam (getUserMedia) stands in for the phone camera.
// Without a webcam or permission, the shutter opens a file chooser instead.
export function CameraPreview({ ref, facing, active, onCapabilities }: CameraPreviewProps) {
  const video = useRef<HTMLVideoElement>(null);
  const [live, setLive] = useState(false);

  useEffect(() => {
    onCapabilities({ hasFlash: false, zoomSteps: [] });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!active || !navigator.mediaDevices?.getUserMedia) return;
    let stream: MediaStream | null = null;
    let cancelled = false;
    navigator.mediaDevices
      .getUserMedia({
        video: {
          facingMode: facing === 'front' ? 'user' : 'environment',
          width: { ideal: 4096 },
          height: { ideal: 3072 },
        },
      })
      .then((result) => {
        if (cancelled) {
          result.getTracks().forEach((track) => track.stop());
          return;
        }
        stream = result;
        if (video.current) video.current.srcObject = result;
        setLive(true);
      })
      .catch(() => setLive(false));
    return () => {
      cancelled = true;
      stream?.getTracks().forEach((track) => track.stop());
      setLive(false);
    };
  }, [active, facing]);

  useImperativeHandle(
    ref,
    () => ({
      capture: () => (live && video.current ? grabFrame(video.current) : pickFile()),
      setZoom() {},
    }),
    [live],
  );

  return (
    <View style={StyleSheet.absoluteFill}>
      <video ref={video} autoPlay playsInline muted style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
      {!live && (
        <View style={styles.notice}>
          <Text style={[type.bodyMedium, styles.noticeText]}>미리보기: 카메라를 쓸 수 없어요</Text>
          <Text style={[type.caption, styles.noticeText, { color: colors.nightMuted }]}>
            셔터를 누르면 사진 파일을 골라 올릴 수 있어요.
          </Text>
        </View>
      )}
    </View>
  );
}

function grabFrame(video: HTMLVideoElement): Promise<Captured> {
  const canvas = document.createElement('canvas');
  canvas.width = video.videoWidth;
  canvas.height = video.videoHeight;
  canvas.getContext('2d')?.drawImage(video, 0, 0);
  return new Promise((resolve, reject) =>
    canvas.toBlob(
      (blob) =>
        blob ? resolve({ uri: URL.createObjectURL(blob), mimeType: 'image/jpeg' }) : reject(new Error('capture')),
      'image/jpeg',
      0.95,
    ),
  );
}

function pickFile(): Promise<Captured> {
  return new Promise((resolve, reject) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = 'image/*';
    input.oncancel = () => reject(new Error('cancelled'));
    input.onchange = () => {
      const file = input.files?.[0];
      if (file) resolve({ uri: URL.createObjectURL(file), mimeType: file.type || 'image/jpeg' });
      else reject(new Error('cancelled'));
    };
    input.click();
  });
}

const styles = StyleSheet.create({
  notice: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    alignItems: 'center',
    justifyContent: 'center',
    padding: spacing.xxl,
    gap: spacing.sm,
    backgroundColor: colors.nightPanel,
  },
  noticeText: { color: colors.nightText, textAlign: 'center' },
});
