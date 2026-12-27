import { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, StyleSheet, Text, View } from 'react-native';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { OriginalUrl, Photo } from '../api/types';
import { Button } from '../ui/components';
import { colors, spacing, type } from '../ui/theme';
import { playbackFailure } from './playback';
import { saveVideo } from './save';

// Plays one video in the viewer. Mounted only for the one on screen, so swiping away stops it.
export function VideoPlayer({ photo, onGone }: { photo: Photo; onGone: (error: unknown) => void }) {
  const [address, setAddress] = useState<OriginalUrl | null>(null);
  const [problem, setProblem] = useState<{ kind: 'unsupported' | 'failed'; message?: string } | null>(null);
  const refreshed = useRef(false);
  // Where to go on from with a new address.
  const position = useRef(0);
  const gone = useRef(onGone);
  useEffect(() => {
    gone.current = onGone;
  });

  const ask = useCallback(
    () =>
      api.getPlaybackUrl(photo.id).then(
        (next) => {
          setProblem(null);
          setAddress(next);
        },
        (error) => {
          setProblem({ kind: 'failed', message: errorMessage(error) });
          gone.current(error);
        },
      ),
    [photo.id],
  );
  useEffect(() => {
    void ask();
  }, [ask]);

  if (problem) {
    return (
      <View style={styles.center}>
        <Text style={[type.body, styles.text]}>
          {problem.kind === 'unsupported'
            ? '이 기기에서는 재생할 수 없는 동영상이에요. 내려받아서 보세요'
            : (problem.message ?? '동영상을 불러오지 못했어요')}
        </Text>
        {problem.kind === 'unsupported' ? (
          <Button title="내려받기" icon="download" variant="light" size="md" onPress={() => saveVideo(photo.id)} />
        ) : (
          <Button
            title="다시 시도"
            variant="outlineLight"
            size="md"
            onPress={() => {
              refreshed.current = false;
              setAddress(null);
              setProblem(null);
              void ask();
            }}
          />
        )}
      </View>
    );
  }
  if (!address) {
    return (
      <View style={styles.center}>
        <ActivityIndicator color={colors.nightText} />
      </View>
    );
  }
  return (
    <video
      key={address.url}
      aria-label="동영상"
      controls
      playsInline
      preload="metadata"
      poster={photo.previewUrl ?? undefined}
      src={address.url}
      style={{ width: '100%', height: '100%', objectFit: 'contain' }}
      onLoadedMetadata={(event) => {
        const video = event.currentTarget;
        // Sound alone: the picture's format is one this browser cannot decode.
        if (video.videoWidth === 0) return setProblem({ kind: 'unsupported' });
        refreshed.current = false;
        if (position.current > 0) video.currentTime = position.current;
      }}
      onTimeUpdate={(event) => {
        position.current = event.currentTarget.currentTime;
      }}
      onError={(event) => {
        const next = playbackFailure(event.currentTarget.error?.code, {
          expired: Date.now() >= new Date(address.expiresAt).getTime(),
          refreshed: refreshed.current,
        });
        if (next !== 'refresh') return setProblem({ kind: next });
        refreshed.current = true;
        setAddress(null);
        void ask();
      }}
    />
  );
}

const styles = StyleSheet.create({
  center: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: spacing.lg, padding: spacing.xl },
  text: { color: colors.nightText, textAlign: 'center' },
});
