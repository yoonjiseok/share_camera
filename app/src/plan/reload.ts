import type { QueryClient } from '@tanstack/react-query';

// A change of a room's kind opens or locks photos and changes the limits: reload what
// shows them.
export function reloadAfterPlanChange(queryClient: QueryClient) {
  for (const key of ['room', 'rooms', 'gathering', 'gatherings', 'photos', 'invite', 'mySubscriptions', 'payments']) {
    void queryClient.invalidateQueries({ queryKey: [key] });
  }
}
