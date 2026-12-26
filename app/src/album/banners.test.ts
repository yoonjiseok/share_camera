import { deletionNotice, pastLockedNotice } from './banners';

describe('photo deletion notice', () => {
  const room = { photoDeletion: { at: '2027-01-10T00:00:00Z', photoCount: 12 }, deletionNoticeDays: 3 };

  it('appears from the number of days the server sends', () => {
    expect(deletionNotice(room, new Date('2027-01-06T23:59:59Z'))).toBeNull();
    expect(deletionNotice(room, new Date('2027-01-07T00:00:00Z'))).toEqual(room.photoDeletion);
    // Past due, waiting for the nightly job.
    expect(deletionNotice(room, new Date('2027-01-10T01:00:00Z'))).toEqual(room.photoDeletion);
  });

  it('is absent when nothing is due to be deleted', () => {
    expect(deletionNotice({ photoDeletion: null, deletionNoticeDays: 3 })).toBeNull();
  });
});

describe('locked photos of past gatherings', () => {
  const lockedPhotos = { count: 7, expiresAt: '2027-01-20T00:00:00Z' };

  it('leaves out the open gathering’s locked photos', () => {
    expect(pastLockedNotice({ lockedPhotos }, 0)).toEqual(lockedPhotos);
    expect(pastLockedNotice({ lockedPhotos }, 5)).toMatchObject({ count: 2 });
    expect(pastLockedNotice({ lockedPhotos }, 7)).toBeNull();
    expect(pastLockedNotice({ lockedPhotos: null }, 0)).toBeNull();
  });
});
