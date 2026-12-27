import { useEffect, useRef } from 'react';

import { createBackStack } from './backStack';

// Made as soon as the module loads, so that its popstate listener is registered before the
// router's: the router must never see the entries added for open layers.
const stack = typeof window !== 'undefined' && window.history ? createBackStack(window) : null;

// For navigating right after a layer was closed from its own button.
export function afterLayersClosed(run: () => void): void {
  if (stack) stack.whenSettled(run);
  else run();
}

// While `open`, the browser's back button calls `onClose` instead of leaving the page.
export function useBackToClose(open: boolean, onClose: () => void): void {
  const close = useRef(onClose);
  useEffect(() => {
    close.current = onClose;
  });
  useEffect(() => {
    if (!open || !stack) return;
    return stack.add(() => close.current());
  }, [open]);
}
