import type { JoinRequest, JoinResponse, Room, Session } from '../api/types';

type Deps = {
  restoreSession(): Promise<Session | null>;
  joinAsGuest(code: string, body: JoinRequest): Promise<JoinResponse>;
  acceptInvite(code: string): Promise<Room>;
};

// Joining from a page without a session. `join` always makes a new participant, so a session
// this browser got meanwhile (another tab) is used instead: otherwise someone who was kicked
// would walk back in under a new name.
export async function enterWithoutSession(
  deps: Deps,
  code: string,
  body: JoinRequest,
): Promise<{ room: Room; user: JoinResponse['user'] | null }> {
  if (await deps.restoreSession()) return { room: await deps.acceptInvite(code), user: null };
  const joined = await deps.joinAsGuest(code, body);
  return { room: joined.room, user: joined.user };
}
