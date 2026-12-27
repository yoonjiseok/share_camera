// What to do when the video element reports an error.
export type PlaybackFailure =
  // Ask for a new address and try again.
  | 'refresh'
  // This browser cannot play the format.
  | 'unsupported'
  // Something else (no connection): offer to try again.
  | 'failed';

// MediaError codes.
const DECODE = 3;
const NOT_SUPPORTED = 4;

// `refreshed`: a new address was already asked for since the video last loaded.
export function playbackFailure(
  code: number | undefined,
  { expired, refreshed }: { expired: boolean; refreshed: boolean },
): PlaybackFailure {
  // An expired address is refused, which looks like a format the browser cannot play.
  if (expired && !refreshed) return 'refresh';
  if (code === DECODE) return 'unsupported';
  // One new address is tried before the format is blamed.
  if (code === NOT_SUPPORTED) return refreshed ? 'unsupported' : 'refresh';
  return refreshed ? 'failed' : 'refresh';
}
