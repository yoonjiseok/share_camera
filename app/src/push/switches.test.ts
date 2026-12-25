import type { RoomNotifications } from '../api/types';
import { NOTIFICATION_SWITCHES } from './switches';

describe('notification switches', () => {
  // Typed as the server's answer, so a switch added to the API has to be added here too.
  const fromServer: RoomNotifications = {
    gathering: true,
    newPhoto: true,
    limit: true,
    lockedExpiring: true,
    summary: true,
    reminder: true,
  };

  it('shows one switch for every switch the server keeps', () => {
    const keys = NOTIFICATION_SWITCHES.map((item) => item.key);
    expect([...keys].sort()).toEqual(Object.keys(fromServer).sort());
    expect(new Set(keys).size).toBe(keys.length);
  });

  it('has the gathering summary and the next-gathering nudge', () => {
    const titleOf = (key: keyof RoomNotifications) => NOTIFICATION_SWITCHES.find((item) => item.key === key)?.title;
    expect(titleOf('summary')).toBe('모임 요약');
    expect(titleOf('reminder')).toBe('다음 모임 알림');
  });

  it('describes every switch', () => {
    for (const item of NOTIFICATION_SWITCHES) {
      expect(item.title).not.toBe('');
      expect(item.description).not.toBe('');
    }
  });
});
