import { readFileSync } from 'node:fs';
import { join } from 'node:path';

import { itxt, latin, png } from './__fixtures__/build';
import { stripLocation } from './stripLocation';

const file = (name: string) => new Blob([new Uint8Array(readFileSync(join(__dirname, '__fixtures__', name)))]);

describe('stripLocation', () => {
  it.each([
    ['gps.jpg', 'image/jpeg'],
    ['gps.heic', 'image/heic'],
  ])('returns %s with the same size, its real type and its capture time', async (name, mimeType) => {
    const original = file(name);
    const stripped = await stripLocation(original);

    expect(stripped.mimeType).toBe(mimeType);
    expect(stripped.blob.type).toBe(mimeType);
    expect(stripped.blob.size).toBe(original.size);
    expect(stripped.takenAt).toBe(new Date(2026, 11, 25, 14, 3, 59).toISOString());
  });

  it('refuses a photo whose location it cannot remove', async () => {
    const compressed = new Blob([png(itxt('XML:com.adobe.xmp', latin('x'), 1))]);
    await expect(stripLocation(compressed)).rejects.toMatchObject({ code: 'LOCATION' });
  });

  it('refuses a file that is not an accepted image, whatever it is called', async () => {
    const video = new File(['....ftypmp42....'], 'holiday.jpg', { type: 'image/jpeg' });
    await expect(stripLocation(video)).rejects.toMatchObject({ code: 'FORMAT' });
  });
});
