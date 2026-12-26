import { ApiError, isRoomClosed } from '../api/errors';
import type { Member } from '../api/types';
import { uniqueMembers, uploaderOf } from './members';
import { REMOVE_BATCH, removeInBatches } from './remove';

const member = (userId: string) => ({ userId }) as Member;

it('keeps one row per person across pages', () => {
  const pages = [{ members: [member('a'), member('b')] }, { members: [member('b'), member('c')] }];
  expect(uniqueMembers(pages).map((item) => item.userId)).toEqual(['a', 'b', 'c']);
});

it('names uploaders from the gathering counts', () => {
  const counts = [
    { userId: 'a', nickname: '하나', profileColor: '#FFFFFF', count: 2, isCreator: true },
    { userId: 'b', nickname: null, profileColor: null, count: 1, isCreator: false },
  ];
  expect(uploaderOf(counts, 'a', 'z').name).toBe('하나');
  expect(uploaderOf(counts, 'a', 'a').name).toBe('나');
  expect(uploaderOf(counts, 'b', 'z').name).toBe('나간 친구');
  expect(uploaderOf(counts, 'x', 'z').name).toBe('친구');
  expect(['a', 'b', 'x'].map((id) => uploaderOf(counts, id, 'z').isCreator)).toEqual([true, false, false]);
});

describe('removeInBatches', () => {
  const ids = Array.from({ length: REMOVE_BATCH * 2 + 1 }, (_, index) => `p${index}`);

  it('sends at most 200 ids a call and reports progress', async () => {
    const sizes: number[] = [];
    const progress: number[] = [];
    const result = await removeInBatches(
      ids,
      async (batch) => void sizes.push(batch.length),
      (done) => progress.push(done),
    );
    expect(sizes).toEqual([200, 200, 1]);
    expect(progress).toEqual([0, 200, 400]);
    expect(result).toEqual({ done: 401, error: null });
  });

  it('stops at a failed batch and says how many went', async () => {
    let calls = 0;
    const result = await removeInBatches(ids, async () => {
      calls += 1;
      if (calls === 2) throw new Error('no');
    });
    expect(calls).toBe(2);
    expect(result.done).toBe(200);
  });
});

it('tells a closed room from other refusals', () => {
  expect(isRoomClosed(new ApiError(403, 'FORBIDDEN'))).toBe(true);
  expect(isRoomClosed(new ApiError(403, 'PHOTO_LOCKED'))).toBe(false);
  expect(isRoomClosed(new ApiError(404, 'NOT_FOUND'))).toBe(false);
  expect(isRoomClosed(null)).toBe(false);
});
