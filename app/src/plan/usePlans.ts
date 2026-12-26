import { useQuery } from '@tanstack/react-query';

import { api } from '../api';

// The plan numbers do not change while the page is open.
export function usePlans() {
  return useQuery({ queryKey: ['plans'], queryFn: api.getPlans, staleTime: Infinity });
}
