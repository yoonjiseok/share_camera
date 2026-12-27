import { type DroppedPhoto, type QueueSnapshot, type UploadItem } from './queue';

// What to tell the user about the upload queue (optionally for one gathering only).
export type UploadStatus =
  | { kind: 'idle' }
  | { kind: 'uploading'; count: number }
  // Something went wrong and will be tried again.
  | { kind: 'retrying'; count: number }
  // The server asked to wait before starting more uploads.
  | { kind: 'waiting'; count: number }
  | { kind: 'offline'; count: number }
  | { kind: 'failed'; count: number; message: string };

const FAILURE_MESSAGES: Record<string, string> = {
  LOCATION: '위치 정보를 지울 수 없어 올리지 않았어요.',
  FILE: '사진 파일을 읽지 못했어요.',
  SIZE: '50MB가 넘는 사진은 올릴 수 없어요.',
  REJECTED_FILE: '올라간 파일이 사진 정보와 달라 올리지 못했어요.',
  QUOTA: '휴대폰 저장 공간이 부족해요. 공간을 비우고 다시 시도해 주세요.',
  FORBIDDEN: '이 방의 멤버가 아니어서 올리지 못했어요.',
  ROOM_DELETED: '방이 지워져서 올리지 못했어요.',
};

export function failureMessage(item: Pick<UploadItem, 'errorCode' | 'errorMessage'>): string {
  const code = item.errorCode ?? '';
  if (item.errorMessage) return item.errorMessage;
  if (code === 'GATHERING_CLOSED') return `${DROP_MESSAGES.window}.`;
  if (code === 'DECODE') return '이 브라우저에서 열 수 없는 사진이라 올리지 못했어요.';
  if (FAILURE_MESSAGES[code]) return FAILURE_MESSAGES[code];
  return '사진을 올리지 못했어요.';
}

export function uploadStatus(snapshot: QueueSnapshot, gatheringId?: string): UploadStatus {
  const items = gatheringId ? snapshot.items.filter((item) => item.gatheringId === gatheringId) : snapshot.items;
  const waiting = items.filter((item) => item.status !== 'failed');
  const pending = waiting.length;
  const failed = items.filter((item) => item.status === 'failed');
  // Retries have no end, so photos that are only waiting must not hide the ones that stopped.
  const stuck = waiting.every((item) => item.status === 'queued' && item.attempts > 0);
  if (pending > 0 && !(stuck && failed.length > 0 && !snapshot.paused && !snapshot.throttled)) {
    if (snapshot.paused === 'offline') return { kind: 'offline', count: pending };
    if (snapshot.throttled) return { kind: 'waiting', count: pending };
    return { kind: waiting.some((item) => item.attempts > 0) ? 'retrying' : 'uploading', count: pending };
  }
  if (failed.length > 0) return { kind: 'failed', count: failed.length, message: failureMessage(failed[0]) };
  return { kind: 'idle' };
}

export function uploadStatusText(status: UploadStatus): string | null {
  switch (status.kind) {
    case 'uploading':
      return `${status.count}장을 방에 올리는 중이에요`;
    case 'retrying':
      return `${status.count}장은 연결을 기다리는 중이에요. 잠시 뒤 다시 올려요`;
    case 'waiting':
      return `올리는 중인 사진이 많아요. ${status.count}장은 잠시 뒤에 이어서 올려요`;
    case 'offline':
      return `인터넷이 연결되면 ${status.count}장을 이어서 올려요`;
    case 'failed':
      return `${status.count}장: ${status.message}`;
    default:
      return null;
  }
}

const DROP_MESSAGES: Record<DroppedPhoto['reason'], string> = {
  window: '올릴 수 있는 기간이 지나 올리지 못했어요',
  decode: '이 브라우저에서 열 수 없는 사진이라 올리지 않았어요',
  refused: '방에서 받지 않아 올리지 못했어요',
  left: '이 방의 멤버가 아니어서 올리지 못했어요',
  deleted: '방이 지워져서 올리지 못했어요',
};

// One line per reason, naming the photos: "IMG_1.HEIC 외 2장: …".
export function droppedText(dropped: Pick<DroppedPhoto, 'name' | 'reason' | 'message'>[]): string[] {
  const names = new Map<string, string[]>();
  for (const photo of dropped) {
    const why = photo.message ?? DROP_MESSAGES[photo.reason];
    names.set(why, [...(names.get(why) ?? []), photo.name]);
  }
  return [...names].map(([why, [first, ...others]]) => {
    const rest = others.length > 0 ? ` 외 ${others.length}장` : '';
    return `${first}${rest}: ${why}`;
  });
}
