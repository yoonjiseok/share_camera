import { createShutter } from './shutter';

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('shutter', () => {
  it('ignores a press while a capture is running, even within the same tick', async () => {
    const shutter = createShutter();
    const first = deferred<string>();
    const capture = jest.fn(() => first.promise);

    const a = shutter.press(capture, () => {});
    const b = shutter.press(capture, () => {});
    first.resolve('shot-1');

    await expect(a).resolves.toBe('shot-1');
    await expect(b).resolves.toBeUndefined();
    expect(capture).toHaveBeenCalledTimes(1);
  });

  it('takes five photos in a row: free again as soon as each capture returned', async () => {
    const shutter = createShutter();
    const busy: boolean[] = [];
    const shots: string[] = [];

    for (const name of ['shot-1', 'shot-2', 'shot-3', 'shot-4', 'shot-5']) {
      // The caller's follow-up work (library save, queueing) is not awaited by the shutter.
      const shot = await shutter.press(async () => name, (value) => busy.push(value));
      if (shot) shots.push(shot);
    }

    expect(shots).toEqual(['shot-1', 'shot-2', 'shot-3', 'shot-4', 'shot-5']);
    expect(busy).toEqual([true, false, true, false, true, false, true, false, true, false]);
  });

  it('is free again after a failed capture', async () => {
    const shutter = createShutter();
    const busy: boolean[] = [];

    await expect(shutter.press(() => Promise.reject(new Error('capture')), (value) => busy.push(value))).rejects.toThrow(
      'capture',
    );
    await expect(shutter.press(async () => 'shot', (value) => busy.push(value))).resolves.toBe('shot');
    expect(busy).toEqual([true, false, true, false]);
  });
});
