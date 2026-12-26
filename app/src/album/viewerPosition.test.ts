import { stayOn } from './viewerPosition';

const before = ['a', 'b', 'c', 'd'];

it('stays on the same photo when photos are added, removed or re-sorted', () => {
  expect(stayOn(before, 'c', ['new', 'a', 'b', 'c', 'd'])).toBe(3);
  expect(stayOn(before, 'c', ['b', 'c', 'd'])).toBe(1);
  expect(stayOn(before, 'c', ['d', 'c', 'b', 'a'])).toBe(1);
});

it('moves to the nearest neighbour when the photo is gone', () => {
  expect(stayOn(before, 'b', ['a', 'c', 'd'])).toBe(1);
  expect(stayOn(before, 'd', ['a', 'b', 'c'])).toBe(2);
  expect(stayOn(before, 'b', ['new', 'a'])).toBe(1);
  expect(stayOn(before, 'b', ['x', 'y'])).toBe(1);
});
