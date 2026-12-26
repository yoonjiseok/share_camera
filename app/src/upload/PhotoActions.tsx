import { useRouter } from 'expo-router';
import { useState } from 'react';
import { View } from 'react-native';

import { pickFiles } from '../importing/pickFiles';
import { setSelection } from '../importing/selection';
import { Button } from '../ui/components';
import { spacing } from '../ui/theme';
import { addPhotos } from './addPhotos';

// The two ways of adding photos to an open gathering. A photo just taken goes up at once;
// chosen ones are confirmed first.
export function PhotoActions({
  gatheringId,
  onDone,
  disabled,
}: {
  gatheringId: string;
  onDone?: () => void;
  // An event room outside its upload period.
  disabled?: boolean;
}) {
  const router = useRouter();
  const [adding, setAdding] = useState(false);

  const take = () =>
    pickFiles('camera', (files) => {
      setAdding(true);
      void addPhotos(gatheringId, files, 'camera').finally(() => {
        setAdding(false);
        onDone?.();
      });
    });

  const choose = () =>
    pickFiles('library', (files) => {
      setSelection(gatheringId, files);
      router.push(`/gatherings/${gatheringId}/import`);
    });

  return (
    <View style={{ flexDirection: 'row', gap: spacing.sm, alignSelf: 'stretch', flex: 1 }}>
      <Button title="사진 찍기" icon="camera" loading={adding} disabled={disabled} style={{ flex: 1 }} onPress={take} />
      <Button title="사진 고르기" icon="image" variant="outline" disabled={disabled} style={{ flex: 1 }} onPress={choose} />
    </View>
  );
}
