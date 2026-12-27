import { ActivityIndicator, Text, View } from 'react-native';

import { errorMessage } from '../../api/errors';
import { Alert } from '../../ui/alert';
import { Button } from '../../ui/components';
import { Icon } from '../../ui/Icon';
import { colors, spacing, type } from '../../ui/theme';
import { useVideoUploads, videoUploader } from '../index';
import { unfinishedText, videoStatusText } from './status';

const row = { minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: spacing.sm } as const;
const body = { flex: 1, paddingVertical: spacing.xs } as const;

// State of the video uploads, under the photos' notice. Renders nothing when there is nothing
// to say.
export function VideoNotice({ gatheringId }: { gatheringId?: string }) {
  const snapshot = useVideoUploads();
  const here = <T extends { gatheringId: string }>(list: T[]) =>
    gatheringId ? list.filter((entry) => entry.gatheringId === gatheringId) : list;
  const items = here(snapshot.items);
  const unfinished = here(snapshot.unfinished);
  const failed = items.filter((item) => item.status === 'failed');
  const text = videoStatusText(items);

  const confirmStop = () =>
    Alert.alert('동영상 올리기를 그만둘까요?', '방금 찍은 동영상은 휴대폰에 없을 수 있어요.', [
      {
        text: '그만두기',
        style: 'destructive',
        onPress: () =>
          items.filter((item) => item.status !== 'failed').forEach((item) => void videoUploader.discard(item.key)),
      },
      { text: '계속 올리기', style: 'cancel' },
    ]);

  const dismiss = () =>
    Alert.alert(`올리다 만 동영상 ${unfinished.length}개를 지울까요?`, '지우면 이어서 올릴 수 없어요.', [
      {
        text: '지우기',
        style: 'destructive',
        onPress: () => {
          for (const record of unfinished) {
            videoUploader.dismiss(record.id).catch((error) => Alert.alert('지우지 못했어요', errorMessage(error)));
          }
        },
      },
      { text: '취소', style: 'cancel' },
    ]);

  return (
    <>
      {text && (
        <View style={row}>
          <ActivityIndicator size="small" color={colors.grey} />
          <View style={body}>
            <Text style={[type.caption, { color: colors.ink }]}>{text}</Text>
            <Text style={type.small}>화면을 닫지 마세요. 닫으면 같은 동영상을 다시 골라야 해요</Text>
          </View>
          <Button title="그만" size="sm" variant="text" onPress={confirmStop} />
        </View>
      )}
      {failed.length > 0 && (
        <View style={row}>
          <Icon name="alert" size={16} color={colors.grey} />
          <View style={body}>
            <Text style={[type.caption, { color: colors.ink }]}>
              동영상 {failed.length}개: {failed[0].message}
            </Text>
          </View>
          <Button title="다시" size="sm" variant="outline" onPress={() => videoUploader.retry()} />
          <Button
            title="지우기"
            size="sm"
            variant="text"
            onPress={() => failed.forEach((item) => void videoUploader.discard(item.key))}
          />
        </View>
      )}
      {unfinished.length > 0 && (
        <View style={row}>
          <Icon name="alert" size={16} color={colors.grey} />
          <View style={body}>
            <Text style={[type.caption, { color: colors.ink }]}>{unfinishedText(unfinished.length)}</Text>
          </View>
          <Button title="지우기" size="sm" variant="text" onPress={dismiss} />
        </View>
      )}
    </>
  );
}
