import { ActivityIndicator, Text, View } from 'react-native';

import { Button } from '../ui/components';
import { Icon } from '../ui/Icon';
import { colors, radius, spacing, type } from '../ui/theme';
import { uploadQueue, useUploadQueue } from './index';
import { uploadStatus, uploadStatusText } from './status';

// One-line state of the upload queue. Renders nothing when there is nothing to say.
export function UploadNotice({ gatheringId, dark }: { gatheringId?: string; dark?: boolean }) {
  const snapshot = useUploadQueue();
  const status = uploadStatus(snapshot, gatheringId);
  const text = uploadStatusText(status);
  if (!text) return null;

  const ink = dark ? colors.nightText : colors.ink;
  const failedIds = snapshot.items
    .filter((item) => item.status === 'failed' && (!gatheringId || item.gatheringId === gatheringId))
    .map((item) => item.id);

  return (
    <View
      accessibilityLiveRegion="polite"
      style={{
        backgroundColor: dark ? colors.night : colors.surface,
        borderRadius: radius.lg,
        paddingVertical: 10,
        paddingHorizontal: 14,
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing.sm,
      }}>
      {status.kind === 'uploading' ? (
        <ActivityIndicator size="small" color={ink} />
      ) : (
        <Icon name={status.kind === 'failed' ? 'alert' : 'wifi'} size={18} color={ink} />
      )}
      <Text style={[type.caption, { flex: 1, color: ink }]}>{text}</Text>
      {status.kind === 'failed' && (
        <>
          <Button title="다시" size="sm" variant={dark ? 'surface' : 'dark'} onPress={() => void uploadQueue.retry()} />
          <Button
            title="지우기"
            size="sm"
            variant="text"
            onPress={() => failedIds.forEach((id) => void uploadQueue.discard(id))}
          />
        </>
      )}
    </View>
  );
}
