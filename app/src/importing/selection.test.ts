import { previewProgress } from './selection';

describe('previewProgress', () => {
  it('waits for every tile that is not made yet', () => {
    expect(previewProgress(3, new Set(), ['a'])).toEqual({ done: 1, total: 3, ready: false });
  });

  it('counts a photo that cannot be opened as done', () => {
    expect(previewProgress(2, new Set(), ['a', null])).toEqual({ done: 2, total: 2, ready: true });
  });

  it('does not wait for a photo the user took out', () => {
    expect(previewProgress(3, new Set([1, 2]), ['a'])).toEqual({ done: 1, total: 1, ready: true });
  });
});
