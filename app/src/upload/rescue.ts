// Keeping a waiting photo: putting its file on the phone, and discarding with a warning. A
// photo just taken may exist nowhere but in the queue.
import { handOver } from '../album/handOver';
import { fileName, type SaveFile } from '../album/saveJob';
import { Alert } from '../ui/alert';
import { uploadQueue } from './index';
import type { UploadItem } from './queue';
import { getBlob } from './store';

export const takenHere = (items: UploadItem[]) => items.filter((item) => item.source === 'camera');

// The originals as queued: their location is already removed.
export async function saveToPhone(items: UploadItem[]): Promise<void> {
  const files: SaveFile[] = [];
  for (const [index, item] of items.entries()) {
    const blob = await getBlob(item.originalKey).catch(() => null);
    if (blob) files.push({ blob, name: await fileName(item, index, blob) });
  }
  await handOver(files);
}

export function confirmDiscard(items: UploadItem[]): void {
  const camera = takenHere(items);
  const warning =
    camera.length > 0
      ? `\n방금 찍은 사진 ${camera.length}장은 휴대폰에 없을 수 있어요. 먼저 저장해 주세요.`
      : '';
  Alert.alert(`사진 ${items.length}장을 지울까요?`, `지우면 이 사진은 올라가지 않아요.${warning}`, [
    ...(camera.length > 0 ? [{ text: '휴대폰에 저장', onPress: () => void saveToPhone(camera) }] : []),
    {
      text: `${items.length}장 지우기`,
      style: 'destructive' as const,
      onPress: () => items.forEach((item) => void uploadQueue.discard(item.id)),
    },
    { text: '취소', style: 'cancel' as const },
  ]);
}
