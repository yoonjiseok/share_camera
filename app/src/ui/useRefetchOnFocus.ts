import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useRef } from 'react';

// No websockets: screens reload their data whenever they come back into focus.
export function useRefetchOnFocus(refetch: () => unknown) {
  // Keep the latest function in a ref so the focus effect runs on focus only,
  // not on every render that passes a new function.
  const latest = useRef(refetch);
  useEffect(() => {
    latest.current = refetch;
  });
  const first = useRef(true);
  useFocusEffect(
    useCallback(() => {
      // The query already fetches on mount; skip the duplicate.
      if (first.current) {
        first.current = false;
        return;
      }
      void latest.current();
    }, []),
  );
}
