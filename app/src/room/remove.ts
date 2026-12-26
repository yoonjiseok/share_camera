import type { QueryClient } from '@tanstack/react-query';

// The server takes at most this many ids in one call.
export const REMOVE_BATCH = 200;

// Removes photos batch by batch, one call after the other. A batch is all or nothing; after
// a failed one the rest is not tried.
export async function removeInBatches(
  ids: string[],
  remove: (batch: string[]) => Promise<unknown>,
  onProgress?: (done: number, total: number) => void,
): Promise<{ done: number; error: unknown }> {
  let done = 0;
  for (let from = 0; from < ids.length; from += REMOVE_BATCH) {
    onProgress?.(done, ids.length);
    const batch = ids.slice(from, from + REMOVE_BATCH);
    try {
      await remove(batch);
    } catch (error) {
      return { done, error };
    }
    done += batch.length;
  }
  return { done, error: null };
}

// After photos or people were taken out: everything that shows or counts them.
export function refreshRoom(queryClient: QueryClient, roomId: string): void {
  for (const key of [['room', roomId], ['gatherings', roomId], ['members', roomId], ['kicked', roomId]]) {
    void queryClient.invalidateQueries({ queryKey: key });
  }
  for (const key of ['gathering', 'photos', 'rooms']) void queryClient.invalidateQueries({ queryKey: [key] });
}
