import type { Photo } from '../api/types';
import { earliestLockExpiry, gridTiles, isViewable, limitSummary, tileKind } from './limit';

const photo = (changes: Partial<Photo> = {}): Photo => ({
  id: 'p1',
  gatheringId: 'g1',
  uploaderId: 'u2',
  status: 'ready',
  source: 'camera',
  width: 4,
  height: 3,
  takenAt: '2026-12-25T10:00:00Z',
  uploadedAt: '2026-12-25T10:00:05Z',
  locked: false,
  lockExpiresAt: null,
  heartCount: 0,
  hearted: false,
  mine: false,
  thumbUrl: 'https://files.example/thumb',
  mediaType: 'photo',
  durationMs: null,
  previewUrl: 'https://files.example/preview',
  ...changes,
});

// Someone else's locked photo: the server sends no addresses.
const lockedOther = (id: string, lockExpiresAt = '2027-01-24T00:00:00Z') =>
  photo({ id, locked: true, lockExpiresAt, thumbUrl: null, previewUrl: null });

describe('limitSummary', () => {
  it('shows used / limit while under the limit', () => {
    expect(limitSummary({ photoLimit: 100, limitWarningAt: 80, visibleCount: 64, lockedCount: 0 })).toEqual({
      state: 'ok',
      used: 64,
      limit: 100,
      lockedCount: 0,
      countLabel: '64 / 100장',
    });
  });

  it('flags "한도 임박" from the count the server sends', () => {
    expect(limitSummary({ photoLimit: 100, limitWarningAt: 80, visibleCount: 79, lockedCount: 0 }).state).toBe('ok');
    expect(limitSummary({ photoLimit: 100, limitWarningAt: 80, visibleCount: 80, lockedCount: 0 }).state).toBe('near');
    expect(limitSummary({ photoLimit: 100, limitWarningAt: 80, visibleCount: 100, lockedCount: 0 }).state).toBe('near');
  });

  it('counts locked photos as used and reports them', () => {
    const summary = limitSummary({ photoLimit: 100, limitWarningAt: 80, visibleCount: 100, lockedCount: 37 });
    expect(summary).toMatchObject({ state: 'over', used: 137, lockedCount: 37, countLabel: '137 / 100장' });
  });

  it('shows no limit for a subscribed room or the first gathering', () => {
    expect(limitSummary({ photoLimit: null, limitWarningAt: null, visibleCount: 250, lockedCount: 0 })).toMatchObject({
      state: 'unlimited',
      limit: null,
      countLabel: '250장',
    });
  });

  it('uses the limit the server sends, not a built-in number', () => {
    expect(limitSummary({ photoLimit: 50, limitWarningAt: 45, visibleCount: 45, lockedCount: 0 })).toMatchObject({
      state: 'near',
      countLabel: '45 / 50장',
    });
  });
});

describe('locked photo display', () => {
  it('shows a lock tile for another member’s locked photo', () => {
    expect(tileKind(lockedOther('p1'))).toBe('locked');
    expect(isViewable(lockedOther('p1'))).toBe(false);
  });

  it('lets the uploader see their own locked photo, marked as locked', () => {
    const mine = photo({ locked: true, mine: true, lockExpiresAt: '2027-01-24T00:00:00Z' });
    expect(tileKind(mine)).toBe('mineLocked');
    expect(isViewable(mine)).toBe(true);
  });

  it('never treats a photo without an address as viewable', () => {
    expect(isViewable(photo({ thumbUrl: null }))).toBe(false);
    expect(isViewable(photo({ locked: true, mine: true, thumbUrl: null }))).toBe(false);
  });

  it('shows normal photos normally', () => {
    expect(tileKind(photo())).toBe('normal');
  });
});

describe('earliestLockExpiry', () => {
  it('is null when nothing is locked', () => {
    expect(earliestLockExpiry([photo(), photo({ lockExpiresAt: '2027-01-01T00:00:00Z' })])).toBeNull();
  });

  it('picks the first date on which a locked photo is deleted', () => {
    const photos = [
      lockedOther('a', '2027-01-24T00:00:00Z'),
      lockedOther('b', '2027-01-20T00:00:00Z'),
      photo({ id: 'c' }),
    ];
    expect(earliestLockExpiry(photos)).toBe('2027-01-20T00:00:00Z');
  });
});

describe('gridTiles', () => {
  it('keeps viewable photos in order and puts lock tiles after them', () => {
    const tiles = gridTiles([photo({ id: 'a' }), lockedOther('x'), photo({ id: 'b' }), lockedOther('y')]);
    expect(tiles.map((tile) => (tile.type === 'photo' ? tile.photo.id : tile.type))).toEqual(['a', 'b', 'lock', 'lock']);
  });

  it('collapses many locked photos into three locks and a "+N" tile', () => {
    const locked = Array.from({ length: 37 }, (_, index) => lockedOther(`l${index}`));
    const tiles = gridTiles([photo({ id: 'a' }), ...locked]);
    expect(tiles.map((tile) => tile.type)).toEqual(['photo', 'lock', 'lock', 'lock', 'more']);
    expect(tiles[4]).toMatchObject({ type: 'more', count: 34 });
  });

  it('keeps my own locked photos in the grid as photos', () => {
    const mine = photo({ id: 'm', locked: true, mine: true });
    expect(gridTiles([mine])).toEqual([{ type: 'photo', photo: mine }]);
  });
});
