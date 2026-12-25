// A photo offered on the "모임 사진 가져오기" confirmation screen.
export type Candidate = {
  key: string;
  previewUri: string;
  // Local file to read; null when it must first be fetched from the photo library (iPhone).
  sourceUri: string | null;
  fileName: string;
  // Null when the file carries no capture time.
  takenAt: string | null;
  // Taken between the gathering's start and end. Photos outside start unselected.
  inWindow: boolean;
};

export type CandidateResult =
  | { status: 'ok'; candidates: Candidate[] }
  | { status: 'denied' }
  | { status: 'cancelled' };

export type TimeWindow = { from: Date; to: Date };

export function isInWindow(takenAt: string | null, window: TimeWindow): boolean {
  if (!takenAt) return false;
  const time = new Date(takenAt).getTime();
  return time >= window.from.getTime() && time <= window.to.getTime();
}

// EXIF dates look like "2026:12:25 14:03:59", in the phone's local time.
export function parseExifDate(value: string | undefined): string | null {
  const match = value?.match(/^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})/);
  if (!match) return null;
  const [year, month, day, hour, minute, second] = match.slice(1).map(Number);
  const date = new Date(year, month - 1, day, hour, minute, second);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

export function extensionOf(fileName: string): string {
  const match = fileName.toLowerCase().match(/\.([a-z0-9]{2,5})(?:\?.*)?$/);
  return match ? match[1] : 'jpg';
}

const MIME_TYPES: Record<string, string> = {
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  heic: 'image/heic',
  heif: 'image/heif',
  png: 'image/png',
  webp: 'image/webp',
};

export function mimeTypeOf(fileName: string): string {
  return MIME_TYPES[extensionOf(fileName)] ?? 'image/jpeg';
}
