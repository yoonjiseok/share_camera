import { useRouter } from 'expo-router';
import { useState } from 'react';
import { View } from 'react-native';

import type { VideoState } from '../api/types';
import { pickFiles } from '../importing/pickFiles';
import { setSelection } from '../importing/selection';
import { Button } from '../ui/components';
import { spacing } from '../ui/theme';
import { addPhotos } from './addPhotos';
import { addVideos } from './video/addVideos';
import { isVideoFile, VIDEO_NOT_ALLOWED_TEXT } from './video/caps';
import { Alert } from '../ui/alert';

// The two ways of adding photos to an open gathering. A photo just taken goes up at once;
// chosen ones are confirmed first.
export function PhotoActions({
  gatheringId,
  onDone,
  disabled,
  video,
}: {
  gatheringId: string;
  onDone?: () => void;
  // An event room outside its upload period.
  disabled?: boolean;
  // The room's video figures, on an event gathering that takes videos.
  video?: VideoState;
}) {
  const router = useRouter();
  const [adding, setAdding] = useState(false);

  const videos = video?.allowed ? video : undefined;

  const add = (work: () => Promise<void>) => {
    setAdding(true);
    void work().finally(() => {
      setAdding(false);
      onDone?.();
    });
  };

  const take = () =>
    pickFiles('camera', (files) => {
      // Some camera apps offer video whatever was asked for.
      if (files.some(isVideoFile) && !videos) return Alert.alert(VIDEO_NOT_ALLOWED_TEXT);
      add(async () => {
        const photos = files.filter((file) => !isVideoFile(file));
        if (photos.length > 0) await addPhotos(gatheringId, photos, 'camera');
        if (videos) await addVideos(gatheringId, files.filter(isVideoFile), 'camera', videos);
      });
    });

  const record = () =>
    pickFiles('video', (files) => videos && add(() => addVideos(gatheringId, files, 'camera', videos)));

  const choose = () =>
    pickFiles(
      'library',
      (files) => {
        setSelection(gatheringId, files);
        router.push(`/gatherings/${gatheringId}/import`);
      },
      { videos: videos !== undefined },
    );

  return (
    <View style={{ gap: spacing.sm, alignSelf: 'stretch', flex: 1 }}>
      <View style={{ flexDirection: 'row', gap: spacing.sm }}>
        <Button title="사진 찍기" icon="camera" loading={adding} disabled={disabled} style={{ flex: 1 }} onPress={take} />
        <Button title="사진 고르기" icon="image" variant="outline" disabled={disabled} style={{ flex: 1 }} onPress={choose} />
      </View>
      {videos && (
        <Button title="동영상 찍기" icon="video" variant="outline" size="md" disabled={disabled || adding} onPress={record} />
      )}
    </View>
  );
}
