import { ActivityIndicator, Text, View } from 'react-native';

import { Button } from '../ui/components';
import { Icon } from '../ui/Icon';
import { colors, GUTTER, spacing, type } from '../ui/theme';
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
        // Dark: a veil over the viewfinder. Light: a plain line of text in the page gutter.
        backgroundColor: dark ? colors.nightVeil : undefined,
        borderRadius: dark ? 10 : 0,
        minHeight: 44,
        paddingHorizontal: dark ? 14 : GUTTER,
        flexDirection: 'row',
        alignItems: 'center',
        gap: spacing.sm,
      }}>
      {status.kind === 'uploading' ? (
        <ActivityIndicator size="small" color={dark ? ink : colors.grey} />
      ) : (
        <Icon name={status.kind === 'failed' ? 'alert' : 'wifi'} size={16} color={dark ? ink : colors.grey} />
      )}
      <Text style={[type.caption, { flex: 1, color: ink }]}>{text}</Text>
      {status.kind === 'failed' && (
        <>
          <Button title="다시" size="sm" variant={dark ? 'outlineLight' : 'outline'} onPress={() => void uploadQueue.retry()} />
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
