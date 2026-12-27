import { Image, Text, View } from 'react-native';

import { Button, Sheet } from '../ui/components';
import { colors, radius, spacing, type } from '../ui/theme';
import { useUploadQueue } from './index';
import { rapidStatusText } from './rapid';
import { rapidShoot, useRapidSession } from './rapidShoot';
import { uploadStatus } from './status';

// Stays up between shots, so that the next one is a single tap.
export function RapidSheet() {
  const session = useRapidSession();
  const snapshot = useUploadQueue();
  // Mounted only while shooting, so that messages about a photo are stacked above it.
  if (!session) return null;
  return (
    <Sheet visible title="연속 촬영" keepOnBackdrop onClose={rapidShoot.dismiss}>
      <View style={{ gap: spacing.md }}>
        <Text accessibilityLiveRegion="polite" style={type.body}>
          {rapidStatusText(session, uploadStatus(snapshot, session.gatheringId))}
        </Text>
        <View aria-hidden style={{ flexDirection: 'row', gap: spacing.sm }}>
          {session.shots.map((shot) => (
            <Image
              key={shot.id}
              source={{ uri: shot.url }}
              style={{ width: 56, height: 56, borderRadius: radius.control, backgroundColor: colors.wash }}
            />
          ))}
        </View>
        <Button title="다음 사진 찍기" icon="camera" style={{ minHeight: 68 }} onPress={rapidShoot.next} />
        <Button title="그만 찍기" variant="text" size="md" onPress={rapidShoot.stop} />
      </View>
    </Sheet>
  );
}
