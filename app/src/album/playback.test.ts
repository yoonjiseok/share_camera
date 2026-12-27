import { playbackFailure } from './playback';

describe('playbackFailure', () => {
  it('asks for a new address once before giving up', () => {
    expect(playbackFailure(4, { expired: false, refreshed: false })).toBe('refresh');
    expect(playbackFailure(4, { expired: false, refreshed: true })).toBe('unsupported');
    expect(playbackFailure(2, { expired: true, refreshed: false })).toBe('refresh');
    expect(playbackFailure(2, { expired: false, refreshed: true })).toBe('failed');
  });

  it('says at once when the format cannot be decoded', () => {
    expect(playbackFailure(3, { expired: false, refreshed: false })).toBe('unsupported');
  });
});
