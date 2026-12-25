import type { QueueSnapshot, UploadItem } from './queue';

// What to tell the user about the upload queue (optionally for one gathering only).
export type UploadStatus =
  | { kind: 'idle' }
  | { kind: 'uploading'; count: number }
  | { kind: 'waitingWifi'; count: number }
  | { kind: 'offline'; count: number }
  | { kind: 'failed'; count: number; message: string };

const FAILURE_MESSAGES: Record<string, string> = {
  LOCATION: '위치 정보를 지울 수 없어 올리지 않았어요.',
  FILE: '사진 파일을 읽지 못했어요.',
  GATHERING_CLOSED: '모임이 끝나서 올리지 못했어요.',
  FORBIDDEN: '이 방의 멤버가 아니어서 올리지 못했어요.',
};

export function failureMessage(item: Pick<UploadItem, 'errorCode'>): string {
  return FAILURE_MESSAGES[item.errorCode ?? ''] ?? '사진을 올리지 못했어요.';
}

export function uploadStatus(snapshot: QueueSnapshot, gatheringId?: string): UploadStatus {
  const items = gatheringId ? snapshot.items.filter((item) => item.gatheringId === gatheringId) : snapshot.items;
  const pending = items.filter((item) => item.status !== 'failed').length;
  const failed = items.filter((item) => item.status === 'failed');
  if (pending > 0) {
    if (snapshot.paused === 'offline') return { kind: 'offline', count: pending };
    if (snapshot.paused === 'cellular') return { kind: 'waitingWifi', count: pending };
    return { kind: 'uploading', count: pending };
  }
  if (failed.length > 0) return { kind: 'failed', count: failed.length, message: failureMessage(failed[0]) };
  return { kind: 'idle' };
}

export function uploadStatusText(status: UploadStatus): string | null {
  switch (status.kind) {
    case 'uploading':
      return `${status.count}장을 방에 올리는 중이에요`;
    case 'waitingWifi':
      return `Wi-Fi에 연결되면 ${status.count}장을 올려요`;
    case 'offline':
      return `인터넷이 연결되면 ${status.count}장을 이어서 올려요`;
    case 'failed':
      return `${status.count}장: ${status.message}`;
    default:
      return null;
  }
}
