// Where a tapped notification leads. The server puts these in the message's data payload.
export type PushTarget = { kind?: string; roomId?: string; gatheringId?: string };

export function toPushTarget(data: Record<string, unknown> | undefined): PushTarget {
  const text = (value: unknown) => (typeof value === 'string' && value ? value : undefined);
  return { kind: text(data?.kind), roomId: text(data?.roomId), gatheringId: text(data?.gatheringId) };
}

const ID = /^[A-Za-z0-9-]{1,64}$/;

// The screen to open, or null when the notification names nothing we can show.
export function pushRoute({ kind, roomId, gatheringId }: PushTarget): `/rooms/${string}` | `/gatherings/${string}` | null {
  const room = roomId && ID.test(roomId) ? (`/rooms/${roomId}` as const) : null;
  // "The room's photos are about to be deleted" and "time to meet again" are about the whole room.
  if (kind === 'grace_expiring' || kind === 'gathering_reminder') return room;
  if (gatheringId && ID.test(gatheringId)) {
    // The summary of an ended gathering opens its album with the most loved photos first.
    return kind === 'gathering_summary' ? `/gatherings/${gatheringId}?sort=hearts` : `/gatherings/${gatheringId}`;
  }
  return room;
}
