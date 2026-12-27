import { useEffect, useState } from 'react';
import { ActivityIndicator, Text, View } from 'react-native';

import { Button } from '../ui/components';
import { Icon } from '../ui/Icon';
import { colors, GUTTER, spacing, type } from '../ui/theme';
import { uploadQueue, useUploadQueue } from './index';
import { canRetry } from './queue';
import { confirmDiscard, saveToPhone, takenHere } from './rescue';
import { droppedText, uploadStatus, uploadStatusText } from './status';
import { persistent } from './store';
import { VideoNotice } from './video/VideoNotice';

// State of the upload queue. Renders nothing when there is nothing to say.
export function UploadNotice({ gatheringId }: { gatheringId?: string }) {
  const snapshot = useUploadQueue();
  const status = uploadStatus(snapshot, gatheringId);
  const text = uploadStatusText(status);
  const here = <T extends { gatheringId: string }>(list: T[]) =>
    gatheringId ? list.filter((entry) => entry.gatheringId === gatheringId) : list;
  const dropped = here(snapshot.dropped);
  const [kept, setKept] = useState(true);
  useEffect(() => {
    void persistent().then(setKept);
  }, []);

  if (!text && dropped.length === 0) {
    return (
      <View accessibilityLiveRegion="polite" style={{ paddingHorizontal: GUTTER }}>
        <VideoNotice gatheringId={gatheringId} />
      </View>
    );
  }
  const failed = here(snapshot.items).filter((item) => item.status === 'failed');
  const camera = takenHere(failed);

  return (
    <View accessibilityLiveRegion="polite" style={{ paddingHorizontal: GUTTER }}>
      {text && (
        <View style={{ minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
          {status.kind === 'uploading' || status.kind === 'waiting' ? (
            <ActivityIndicator size="small" color={colors.grey} />
          ) : (
            <Icon name={status.kind === 'failed' ? 'alert' : 'wifi'} size={16} color={colors.grey} />
          )}
          <View style={{ flex: 1, paddingVertical: spacing.xs }}>
            <Text style={[type.caption, { color: colors.ink }]}>{text}</Text>
            {status.kind !== 'failed' && (
              <Text style={type.small}>
                {kept
                  ? '닫으면 멈춰요. 곧 다시 열면 이어서 올려요 (오래 두면 사라질 수 있어요)'
                  : '페이지를 닫지 마세요. 이 브라우저에서는 남은 사진이 사라져요'}
              </Text>
            )}
          </View>
          {status.kind === 'failed' && (
            <>
              {failed.some(canRetry) && (
                <Button title="다시" size="sm" variant="outline" onPress={() => void uploadQueue.retry()} />
              )}
              <Button title="지우기" size="sm" variant="text" onPress={() => confirmDiscard(failed)} />
            </>
          )}
        </View>
      )}
      {status.kind === 'failed' && camera.length > 0 && (
        <Button
          title="휴대폰에 저장"
          icon="download"
          size="sm"
          variant="outline"
          style={{ alignSelf: 'flex-start', marginBottom: spacing.xs }}
          onPress={() => void saveToPhone(camera)}
        />
      )}
      {dropped.length > 0 && (
        <View style={{ minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: spacing.sm }}>
          <Icon name="alert" size={16} color={colors.grey} />
          <View style={{ flex: 1, paddingVertical: spacing.xs }}>
            {droppedText(dropped).map((line) => (
              <Text key={line} style={[type.caption, { color: colors.ink }]}>
                {line}
              </Text>
            ))}
          </View>
          <Button
            title="확인"
            size="sm"
            variant="text"
            onPress={() => void uploadQueue.dismissDropped(dropped.map((photo) => photo.id))}
          />
        </View>
      )}
      <VideoNotice gatheringId={gatheringId} />
    </View>
  );
}
