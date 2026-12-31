import type { QueryClient } from '@tanstack/react-query';

import type { Room } from '../api/types';

// What the cache forgets about a room that is gone for this participant.

export function dropFromRoomList(queryClient: QueryClient, roomId: string | undefined) {
  queryClient.setQueryData<{ rooms: Room[] }>(['rooms'], (data) =>
    data ? { rooms: data.rooms.filter((room) => room.id !== roomId) } : data,
  );
}

// `ids`: the room's own id and its gatherings'. Call once no screen shows them: removed
// under a screen that does, they would be asked for again.
export function removeRoomQueries(queryClient: QueryClient, ids: ReadonlySet<string | undefined>) {
  queryClient.removeQueries({
    predicate: (query) => query.queryKey[1] !== undefined && ids.has(query.queryKey[1] as string),
  });
}
