import { videoHash } from './hash';

const blob = (bytes: number[]) => new Blob([new Uint8Array(bytes)]);

describe('videoHash', () => {
  const base = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];

  it('covers the size, the head and the tail only', async () => {
    const hash = await videoHash(blob(base), 3);
    expect(hash).toMatch(/^[0-9a-f]{64}$/);
    // The middle does not count.
    expect(await videoHash(blob([1, 2, 3, 0, 0, 0, 0, 8, 9, 10]), 3)).toBe(hash);
    expect(await videoHash(blob([0, 2, 3, 4, 5, 6, 7, 8, 9, 10]), 3)).not.toBe(hash);
    expect(await videoHash(blob([1, 2, 3, 4, 5, 6, 7, 8, 9, 0]), 3)).not.toBe(hash);
    expect(await videoHash(blob([1, 2, 3, 8, 9, 10]), 3)).not.toBe(hash);
  });

  it('takes a file shorter than the window', async () => {
    expect(await videoHash(blob([1]), 100)).toMatch(/^[0-9a-f]{64}$/);
  });
});
