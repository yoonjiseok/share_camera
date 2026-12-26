// What is queued, hashed and sent as the original is exactly the file with its location
// removed.
import { createHash, webcrypto } from 'node:crypto';

import { itxt, jpeg, latin, packet, png, utf8, xmpSegment } from '../importing/__fixtures__/build';
import { removeGpsMetadata } from '../importing/exifGps';
import { Alert } from '../ui/alert';
import { addPhotos } from './addPhotos';
import { uploadQueue } from './index';
import { files } from './platform';
import { addBlob } from './store';

// ESM only, and no ZIP is made here.
jest.mock('client-zip', () => ({ downloadZip: jest.fn() }));
jest.mock('./index', () => ({ uploadQueue: { enqueue: jest.fn(async () => {}) } }));
jest.mock('./thumbnails', () => ({
  makeCopies: async () => ({ thumb: new Blob(['t']), preview: new Blob(['p']), width: 4, height: 3 }),
}));
jest.mock('./store', () => {
  const blobs = new Map<string, Blob>();
  return {
    addBlob: async (blob: Blob) => {
      const key = `k${blobs.size}`;
      blobs.set(key, blob);
      return key;
    },
    getBlob: async (key: string) => blobs.get(key) ?? null,
    removeBlobs: async () => {},
  };
});

const enqueue = uploadQueue.enqueue as jest.Mock;
const bytesOf = async (blob: Blob) => new Uint8Array(await blob.arrayBuffer());
const located = () =>
  jpeg(xmpSegment(utf8(packet('', 'xmlns:p="http://ns.adobe.com/photoshop/1.0/" p:City="Seoul"'))));

it('queues every file through stripLocation, and refuses what it cannot clean', async () => {
  const alert = jest.spyOn(Alert, 'alert').mockImplementation(() => {});
  const clean = located();
  removeGpsMetadata(clean);
  const picked = [
    new File([located()], 'a.jpg'),
    new File([png(itxt('XML:com.adobe.xmp', latin('x'), 1))], 'b.png'),
    new File([located()], 'c.jpg'),
  ];

  await addPhotos('g1', picked, 'picker');

  expect(enqueue).toHaveBeenCalledTimes(2);
  for (const [input] of enqueue.mock.calls) expect(await bytesOf(input.blob)).toEqual(clean);
  expect(Buffer.from(clean).includes('Seoul')).toBe(false);
  expect(alert.mock.calls[0][1]).toBe('b.png: 위치 정보를 지울 수 없어요');
});

it('hashes and PUTs exactly the queued bytes as the original', async () => {
  Object.defineProperty(globalThis, 'crypto', { value: webcrypto, configurable: true });
  const sent: Blob[] = [];
  const fetchFn = jest.spyOn(globalThis, 'fetch').mockImplementation(async (_url, init) => {
    sent.push(init?.body as Blob);
    return { ok: true } as Response;
  });
  const clean = located();
  removeGpsMetadata(clean);
  const originalKey = await addBlob(new Blob([clean], { type: 'image/jpeg' }));

  const prepared = await files.prepare({ originalKey } as never);
  await files.put('https://storage.invalid/o', originalKey, 'image/jpeg');

  expect(prepared.contentHash).toBe(createHash('sha256').update(clean).digest('hex'));
  expect(prepared.byteSize).toBe(clean.length);
  expect(await bytesOf(sent[0])).toEqual(clean);
  fetchFn.mockRestore();
});

it('asks the browser to keep its storage when the first photo is queued, once', async () => {
  const persist = jest.fn(async () => true);
  Object.defineProperty(globalThis.navigator, 'storage', { value: { persist }, configurable: true });
  await files.add(new Blob(['a']));
  await files.add(new Blob(['b']));
  expect(persist).toHaveBeenCalledTimes(1);
});

it('refuses a file over 50MB before reading or queueing it', async () => {
  const alert = jest.spyOn(Alert, 'alert').mockImplementation(() => {});
  alert.mockClear();
  enqueue.mockClear();
  const huge = new File([jpeg()], 'huge.jpg');
  Object.defineProperty(huge, 'size', { value: 52_428_801 });
  const read = jest.spyOn(huge, 'arrayBuffer');

  await addPhotos('g1', [huge], 'picker');

  expect(read).not.toHaveBeenCalled();
  expect(enqueue).not.toHaveBeenCalled();
  expect(alert.mock.calls[0][1]).toBe('huge.jpg: 50MB가 넘는 사진은 올릴 수 없어요');
});
