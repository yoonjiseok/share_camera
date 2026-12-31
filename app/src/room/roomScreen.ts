import type { LimitSummary } from '../album/limit';
import type { RoomDetail } from '../api/types';
import type { WindowState } from '../plan/dates';
import { PAGE_WIDTH } from '../ui/theme';

// What the room screen and the album inside it show. Display only.

export type RoomTab = 'photos' | 'qr';

// `?tab=qr` opens the invite tab; anything else is the photos.
export function parseRoomTab(value: string | string[] | undefined): RoomTab {
  return (Array.isArray(value) ? value[0] : value) === 'qr' ? 'qr' : 'photos';
}

export const roomQrPath = (roomId: string) => `/rooms/${roomId}?tab=qr` as const;

// The page that shows nothing but the code, for putting up in front of guests.
export const roomQrDisplayPath = (roomId: string) => `/rooms/${roomId}/qr` as const;

// The gathering whose photos fill the photos tab, or null when there is none to show: an
// event room has its one gathering at all times, other rooms the open one.
export function roomAlbumId(room: Pick<RoomDetail, 'prepaid' | 'openGathering'>): string | null {
  return room.prepaid?.eventGatheringId ?? room.openGathering?.id ?? null;
}

export type AlbumBar =
  // Acting on the selected photos.
  | 'select'
  // "사진 찍기" / "사진 고르기".
  | 'upload'
  // A finished gathering: how much there is, and adding what is still missing.
  | 'finished'
  | 'none';

export function albumBar({
  selecting,
  phase,
  open,
  used,
  importOpen,
}: {
  selecting: boolean;
  // The upload window of an event room's gathering; null for any other gathering.
  phase: WindowState | null;
  open: boolean;
  used: number;
  importOpen: boolean;
}): AlbumBar {
  if (selecting) return 'select';
  // An event room has a bar only while it takes uploads.
  if (phase !== null) return phase === 'during' ? 'upload' : 'none';
  if (open) return 'upload';
  return used > 0 || importOpen ? 'finished' : 'none';
}

// The row above the photos on the room screen. `live`: it gets the rose dot.
export function albumStatus(
  summary: Pick<LimitSummary, 'state' | 'countLabel'>,
  { open, event }: { open: boolean; event: boolean },
): { live: boolean; text: string } {
  const live = open && !event;
  const count = `사진 ${summary.countLabel}`;
  if (!live) return { live, text: count };
  return { live, text: `모임 중 · ${count}${summary.state === 'near' ? ' · 한도 임박' : ''}` };
}

const QR_MAX = 288;
const QR_MIN = 160;
// Height taken on the QR tab by everything from the top of the screen to "링크 복사",
// apart from the code itself.
const QR_AROUND = 394;

// As large as fits without scrolling the buttons off a small phone.
export function qrSize(width: number, height: number, gutter: number): number {
  const fit = Math.min(Math.min(width, PAGE_WIDTH) - gutter * 2, height - QR_AROUND, QR_MAX);
  return Math.max(QR_MIN, Math.floor(fit));
}
