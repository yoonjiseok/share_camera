import { useEffect, useState } from 'react';

import { CONTROLS_IDLE_MS } from './qrDisplay';

// The browser behaviour of the QR display page.

// Keeps the screen on while `on` and the page is in view, where the browser can. Separate
// from the uploads' lock (upload/platform.ts), so that neither releases the other's.
export function useScreenAwake(on: boolean): void {
  useEffect(() => {
    if (!on || !navigator.wakeLock) return;
    let stopped = false;
    let asking = false;
    let lock: WakeLockSentinel | null = null;
    const acquire = () => {
      if (asking || (lock && !lock.released) || document.visibilityState !== 'visible') return;
      asking = true;
      navigator.wakeLock.request('screen').then(
        (sentinel) => {
          asking = false;
          if (stopped) void sentinel.release();
          else lock = sentinel;
        },
        // Refused (low battery, for one): the page works without it.
        () => (asking = false),
      );
    };
    acquire();
    // The browser takes the lock back when the page is hidden.
    document.addEventListener('visibilitychange', acquire);
    return () => {
      stopped = true;
      document.removeEventListener('visibilitychange', acquire);
      void lock?.release();
    };
  }, [on]);
}

// True once nobody has touched, moved or typed for a while.
export function useIdle(): boolean {
  const [idle, setIdle] = useState(false);
  useEffect(() => {
    let timer = setTimeout(() => setIdle(true), CONTROLS_IDLE_MS);
    const wake = () => {
      setIdle(false);
      clearTimeout(timer);
      timer = setTimeout(() => setIdle(true), CONTROLS_IDLE_MS);
    };
    const events = ['pointerdown', 'pointermove', 'keydown'];
    events.forEach((name) => window.addEventListener(name, wake));
    return () => {
      clearTimeout(timer);
      events.forEach((name) => window.removeEventListener(name, wake));
    };
  }, []);
  return idle;
}

// `supported` is false where a page cannot go full screen (iPhone). Leaving the screen
// leaves full screen.
export function useFullscreen() {
  const supported = document.fullscreenEnabled === true;
  const [active, setActive] = useState(() => !!document.fullscreenElement);
  useEffect(() => {
    const changed = () => setActive(!!document.fullscreenElement);
    document.addEventListener('fullscreenchange', changed);
    return () => {
      document.removeEventListener('fullscreenchange', changed);
      if (document.fullscreenElement) void document.exitFullscreen().catch(() => undefined);
    };
  }, []);
  const toggle = () => {
    const done = document.fullscreenElement
      ? document.exitFullscreen()
      : document.documentElement.requestFullscreen();
    void done.catch(() => undefined);
  };
  return { supported, active, toggle };
}
