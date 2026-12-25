// The shutter takes one photo at a time, and is free again the moment that photo is taken.
// Saving to the library and queueing the upload happen after it is released, so they can
// never swallow the next press.
export function createShutter() {
  let busy = false;
  return {
    // Resolves with the photo, or undefined when the press was ignored because a capture
    // was still running (or the camera returned nothing).
    async press<T>(capture: () => Promise<T | undefined>, onBusyChange: (busy: boolean) => void): Promise<T | undefined> {
      if (busy) return undefined;
      busy = true;
      onBusyChange(true);
      try {
        return await capture();
      } finally {
        busy = false;
        onBusyChange(false);
      }
    },
  };
}
