import { pushRoute, toPushTarget } from './target';

describe('push target', () => {
  it('opens the gathering when the notification names one', () => {
    expect(pushRoute(toPushTarget({ kind: 'new_photo', roomId: 'r1', gatheringId: 'g1' }))).toBe('/gatherings/g1');
  });

  it('opens the room for a grace_expiring notification', () => {
    expect(pushRoute(toPushTarget({ kind: 'grace_expiring', roomId: 'r1' }))).toBe('/rooms/r1');
    expect(pushRoute(toPushTarget({ kind: 'grace_expiring', roomId: 'r1', gatheringId: 'g1' }))).toBe('/rooms/r1');
  });

  it('opens the album sorted by hearts for a gathering summary', () => {
    expect(pushRoute(toPushTarget({ kind: 'gathering_summary', roomId: 'r1', gatheringId: 'g1' }))).toBe(
      '/gatherings/g1?sort=hearts',
    );
    // Without a usable gathering there is only the room to open.
    expect(pushRoute(toPushTarget({ kind: 'gathering_summary', roomId: 'r1' }))).toBe('/rooms/r1');
    expect(pushRoute(toPushTarget({ kind: 'gathering_summary', roomId: 'r1', gatheringId: 'g1?x=1' }))).toBe('/rooms/r1');
  });

  it('opens the room for a gathering reminder', () => {
    expect(pushRoute(toPushTarget({ kind: 'gathering_reminder', roomId: 'r1' }))).toBe('/rooms/r1');
    expect(pushRoute(toPushTarget({ kind: 'gathering_reminder', roomId: 'r1', gatheringId: 'g1' }))).toBe('/rooms/r1');
    expect(pushRoute(toPushTarget({ kind: 'gathering_reminder' }))).toBeNull();
  });

  it('opens the room when only the room is named', () => {
    expect(pushRoute(toPushTarget({ roomId: 'r1' }))).toBe('/rooms/r1');
  });

  it('goes nowhere for missing or malformed data', () => {
    expect(pushRoute(toPushTarget(undefined))).toBeNull();
    expect(pushRoute(toPushTarget({ roomId: 42 }))).toBeNull();
    expect(pushRoute(toPushTarget({ roomId: '../settings' }))).toBeNull();
  });
});
