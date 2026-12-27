import { HEARTS_REFRESH_MS, PHOTO_ADDRESS_MAX_AGE_MS } from '../constants';
import { gatheringSignature, shouldReloadPhotos, type ListState } from './polling';

const uploader = (userId: string, count: number) => ({ userId, count, nickname: userId, profileColor: null, isCreator: false });
const detail = { photoCount: 3, visibleCount: 3, lockedCount: 0, uploaderCounts: [uploader('a', 2), uploader('b', 1)] };

describe('gathering signature', () => {
  const base = gatheringSignature(detail);

  it('changes when a photo is added, removed, locked or unlocked', () => {
    expect(gatheringSignature({ ...detail, photoCount: 4, visibleCount: 4 })).not.toBe(base);
    expect(gatheringSignature({ ...detail, photoCount: 2, visibleCount: 2 })).not.toBe(base);
    expect(gatheringSignature({ ...detail, visibleCount: 2, lockedCount: 1 })).not.toBe(base);
    // One removed and another person's added: the totals are the same.
    expect(gatheringSignature({ ...detail, uploaderCounts: [uploader('a', 1), uploader('b', 2)] })).not.toBe(base);
  });

  it('ignores the order of the uploaders', () => {
    expect(gatheringSignature({ ...detail, uploaderCounts: [...detail.uploaderCounts].reverse() })).toBe(base);
  });
});

describe('reloading the photo list', () => {
  const state: ListState = { allowed: true, open: true, sort: 'recent', signature: 's', listed: 's', ageMs: 0 };

  it('happens when the counts changed, also just after the gathering ended', () => {
    expect(shouldReloadPhotos(state)).toBe(false);
    expect(shouldReloadPhotos({ ...state, signature: 't' })).toBe(true);
    expect(shouldReloadPhotos({ ...state, signature: 't', open: false })).toBe(true);
  });

  it('happens slowly in the hearts order', () => {
    expect(shouldReloadPhotos({ ...state, sort: 'hearts', ageMs: HEARTS_REFRESH_MS - 1 })).toBe(false);
    expect(shouldReloadPhotos({ ...state, sort: 'hearts', ageMs: HEARTS_REFRESH_MS })).toBe(true);
    expect(shouldReloadPhotos({ ...state, ageMs: HEARTS_REFRESH_MS })).toBe(false);
  });

  it('happens before the view addresses expire', () => {
    expect(shouldReloadPhotos({ ...state, ageMs: PHOTO_ADDRESS_MAX_AGE_MS })).toBe(true);
    expect(shouldReloadPhotos({ ...state, ageMs: PHOTO_ADDRESS_MAX_AGE_MS, open: false })).toBe(false);
  });

  it('never happens while it is not allowed', () => {
    expect(shouldReloadPhotos({ ...state, allowed: false, signature: 't', ageMs: PHOTO_ADDRESS_MAX_AGE_MS })).toBe(false);
  });
});
