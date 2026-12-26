import { encodeWithin, fitWithin, makeTile, TILE_TIMEOUT_MS } from './thumbnails';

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

describe('encodeWithin', () => {
  // A fake encoder whose size follows quality and pixel count.
  const sizes: [number, number][] = [];
  const encode = async (quality: number, scale: number) => {
    sizes.push([quality, scale]);
    return { size: Math.round(1000 * quality * scale * scale) } as Blob;
  };
  beforeEach(() => sizes.splice(0));

  it('keeps the first result that fits', async () => {
    expect((await encodeWithin(encode, 0.85, 1000)).size).toBe(850);
    expect(sizes).toEqual([[0.85, 1]]);
  });

  it('lowers the quality first, then the size', async () => {
    expect((await encodeWithin(encode, 0.85, 300)).size).toBeLessThanOrEqual(300);
    expect(sizes.filter(([, scale]) => scale === 1).map(([quality]) => quality)).toContain(0.5);
    expect(sizes.at(-1)?.[1]).toBeLessThan(1);
  });

  it('gives up rather than declaring something over the maximum', async () => {
    await expect(encodeWithin(encode, 0.7, 0)).rejects.toMatchObject({ code: 'DECODE' });
  });
});

describe('makeTile', () => {
  const original = globalThis.createImageBitmap;
  afterEach(() => {
    globalThis.createImageBitmap = original;
    jest.useRealTimers();
  });

  it('gives up on a decode that never answers', async () => {
    jest.useFakeTimers();
    globalThis.createImageBitmap = () => new Promise<ImageBitmap>(() => {});
    const tile = makeTile(new Blob(['x']));
    await jest.advanceTimersByTimeAsync(TILE_TIMEOUT_MS);
    await expect(tile).resolves.toBeNull();
  });
});
