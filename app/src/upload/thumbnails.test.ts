import { fitWithin } from './thumbnails';

describe('fitWithin', () => {
  it('limits the longest edge and keeps the shape', () => {
    expect(fitWithin(4032, 3024, 2048)).toEqual({ width: 2048, height: 1536 });
    expect(fitWithin(3024, 4032, 480)).toEqual({ width: 360, height: 480 });
  });

  it('never enlarges and never reaches zero', () => {
    expect(fitWithin(320, 240, 480)).toEqual({ width: 320, height: 240 });
    expect(fitWithin(20_000, 10, 480)).toEqual({ width: 480, height: 1 });
  });
});
