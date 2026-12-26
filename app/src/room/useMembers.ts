import { keepPreviousData, useInfiniteQuery } from '@tanstack/react-query';
import { useMemo } from 'react';

import { api } from '../api';
import type { MemberSort } from '../api/types';
import { uniqueMembers } from './members';

// The room's current members, a page at a time. Never polled.
export function useMembers(roomId: string, { q = '', sort = 'joined' as MemberSort, enabled = true } = {}) {
  const query = useInfiniteQuery({
    queryKey: ['members', roomId, { q, sort }],
    queryFn: ({ pageParam }) => api.listMembers(roomId, { q, sort, cursor: pageParam }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    // The old list stays while the next search is on its way.
    placeholderData: keepPreviousData,
    enabled,
  });
  const members = useMemo(() => uniqueMembers(query.data?.pages ?? []), [query.data]);
  const loadMore = () => {
    if (query.hasNextPage && !query.isFetchingNextPage) void query.fetchNextPage();
  };
  return { ...query, members, loadMore };
}
