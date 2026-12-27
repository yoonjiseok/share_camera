import type { VideoItem } from './uploader';

// One line about the videos on their way; null when none is.
export function videoStatusText(items: VideoItem[]): string | null {
  const active = items.filter((item) => item.status !== 'failed');
  if (active.length === 0) return null;
  const total = active.reduce((sum, item) => sum + item.byteSize, 0);
  const sent = active.reduce((sum, item) => sum + item.sent, 0);
  // 100% is only true once the room has it, and then the line is gone.
  const percent = total > 0 ? Math.min(99, Math.floor((sent / total) * 100)) : 0;
  const count = `동영상 ${active.length}개`;
  // One goes at a time; the first speaks for all.
  if (active[0].status === 'offline') return `인터넷이 연결되면 ${count}를 이어서 올려요 · ${percent}%`;
  if (active[0].status === 'waiting') return `${count}는 연결을 기다리는 중이에요 · ${percent}%`;
  return `${count} 올리는 중 · ${percent}%`;
}

export const unfinishedText = (count: number) =>
  `올리다 만 동영상이 ${count}개 있어요. 같은 동영상을 다시 고르면 이어서 올려요`;
