import type { RoomNotifications } from '../api/types';

// The per-room notification switches, in the order room settings shows them. One per switch
// the server keeps for a member (RoomNotifications).
export const NOTIFICATION_SWITCHES: readonly {
  key: keyof RoomNotifications;
  title: string;
  description: string;
}[] = [
  { key: 'gathering', title: '모임 시작', description: '누군가 모임을 시작하면 알려요' },
  { key: 'newPhoto', title: '새 사진', description: '친구가 올린 사진을 묶어서 알려요' },
  { key: 'summary', title: '모임 요약', description: '모임이 끝나면 사진이 몇 장 모였는지 알려요' },
  { key: 'reminder', title: '다음 모임 알림', description: '한동안 모임이 없으면 다시 모이자고 알려요' },
  { key: 'limit', title: '한도 임박', description: '모임의 무료 장수 한도에 가까워지면 알려요' },
  // One switch for both deletion notices: locked photos, and a room that is no longer subscribed.
  { key: 'lockedExpiring', title: '사진 삭제 예정', description: '잠긴 사진이나 방의 사진이 지워지기 전에 알려요' },
];
