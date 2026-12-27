// Korean date and number formatting for screen text. Always Korean time, whatever time zone
// the phone is in.
const timeZone = 'Asia/Seoul';

export function formatDate(iso: string): string {
  return new Date(iso).toLocaleDateString('ko-KR', { timeZone, month: 'long', day: 'numeric' });
}

export function formatDateTime(iso: string): string {
  return new Date(iso).toLocaleString('ko-KR', {
    timeZone,
    month: 'long',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
  });
}

export function formatTime(iso: string): string {
  return new Date(iso).toLocaleTimeString('ko-KR', { timeZone, hour: 'numeric', minute: '2-digit' });
}

// A video's length on its tile: "0:07", "4:59".
export function formatDuration(ms: number): string {
  const seconds = Math.max(1, Math.floor(ms / 1000));
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}`;
}

// A limit in words, with its subject particle: "5분이", "90초가".
export function formatLength(seconds: number): string {
  return seconds % 60 === 0 ? `${seconds / 60}분이` : `${seconds}초가`;
}

// "12.4GB", "1GB", "850MB"; binary units, as the server's caps are set.
export function formatBytes(bytes: number): string {
  const gib = bytes / 2 ** 30;
  if (gib >= 1) return `${Math.round(gib * 10) / 10}GB`;
  return `${Math.round(bytes / 2 ** 20)}MB`;
}
