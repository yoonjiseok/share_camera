import { UploadError } from './errors';
import type { DroppedPhoto, QueueDeps, UploadItem } from './queue';
import type { VideoDeps, VideoRecord } from './video/uploader';

// The queue and its files in IndexedDB, so they survive a reload or a closed tab.
// Where IndexedDB cannot be opened (some private modes) everything is kept in memory and
// `persistent()` turns false, so the user can be told.

type StoreName = 'items' | 'dropped' | 'blobs' | 'videos';
type StoredBlob = { key: string; blob: Blob; createdAt: number };

const DB_NAME = 'sharecamera-upload';
const ORPHAN_AGE_MS = 60 * 60_000;

let opening: Promise<IDBDatabase | null> | null = null;
let opened = false;
const memory: Record<StoreName, Map<string, unknown>> = { items: new Map(), dropped: new Map(), blobs: new Map(), videos: new Map() };

function open(): Promise<IDBDatabase | null> {
  opening ??= new Promise((resolve, reject) => {
    try {
      const request = indexedDB.open(DB_NAME, 2);
      request.onupgradeneeded = () => {
        const create = (name: StoreName, keyPath: string) => {
          if (!request.result.objectStoreNames.contains(name)) request.result.createObjectStore(name, { keyPath });
        };
        create('items', 'id');
        create('dropped', 'id');
        create('blobs', 'key');
        // Only what an unfinished video was: never the video itself.
        create('videos', 'id');
      };
      request.onsuccess = () => {
        const db = request.result;
        // The browser may close the connection itself: the next use opens a new one.
        db.onclose = () => (opening = null);
        db.onversionchange = () => {
          db.close();
          opening = null;
        };
        opened = true;
        resolve(db);
      };
      // Once it has worked, a failed reopening is tried again later rather than replaced by
      // the in-memory store, which does not have what was saved.
      request.onerror = () => {
        if (!opened) return resolve(null);
        opening = null;
        reject(request.error);
      };
    } catch {
      resolve(null);
    }
  });
  return opening;
}

export async function persistent(): Promise<boolean> {
  return (await open()) !== null;
}

const isQuota = (error: unknown) => (error as { name?: string } | null)?.name === 'QuotaExceededError';

// One transaction on one store; `work` returns a reader for the result.
async function run<T>(name: StoreName, mode: IDBTransactionMode, work: (store: IDBObjectStore) => () => T): Promise<T> {
  let db = (await open()) as IDBDatabase;
  let transaction: IDBTransaction;
  try {
    transaction = db.transaction(name, mode);
  } catch (error) {
    // Closed without telling: open again, once.
    if ((error as { name?: string }).name !== 'InvalidStateError') throw error;
    opening = null;
    db = (await open()) as IDBDatabase;
    transaction = db.transaction(name, mode);
  }
  // Nothing is awaited from here on: an idle transaction commits by itself.
  return new Promise<T>((resolve, reject) => {
    const result = work(transaction.objectStore(name));
    transaction.oncomplete = () => resolve(result());
    const fail = () => reject(isQuota(transaction.error) ? new UploadError('QUOTA') : transaction.error);
    transaction.onabort = fail;
    transaction.onerror = fail;
  });
}

async function all<T>(name: StoreName): Promise<T[]> {
  if (!(await persistent())) return [...memory[name].values()] as T[];
  return run(name, 'readonly', (store) => {
    const request = store.getAll();
    return () => request.result as T[];
  });
}

async function put(name: StoreName, key: string, value: unknown): Promise<void> {
  if (!(await persistent())) return void memory[name].set(key, value);
  try {
    await run(name, 'readwrite', (store) => {
      store.put(value);
      return () => undefined;
    });
  } catch (error) {
    throw isQuota(error) ? new UploadError('QUOTA') : error;
  }
}

async function get<T>(name: StoreName, key: string): Promise<T | undefined> {
  if (!(await persistent())) return memory[name].get(key) as T | undefined;
  return run(name, 'readonly', (store) => {
    const request = store.get(key);
    return () => request.result as T | undefined;
  });
}

async function del(name: StoreName, keys: string[]): Promise<void> {
  if (!(await persistent())) return void keys.forEach((key) => memory[name].delete(key));
  await run(name, 'readwrite', (store) => {
    keys.forEach((key) => store.delete(key));
    return () => undefined;
  });
}

export const storage: QueueDeps['storage'] = {
  async load() {
    return { items: await all<UploadItem>('items'), dropped: await all<DroppedPhoto>('dropped') };
  },
  addItem: (item) => put('items', item.id, item),
  async updateItem(id, changes) {
    if (!(await persistent())) {
      const current = memory.items.get(id) as UploadItem | undefined;
      if (current) memory.items.set(id, { ...current, ...changes });
      return memory.items.get(id) as UploadItem | undefined;
    }
    // Read and write in one transaction, so a discarded item is not brought back.
    let next: UploadItem | undefined;
    return run('items', 'readwrite', (store) => {
      const request = store.get(id);
      request.onsuccess = () => {
        if (!request.result) return;
        next = { ...(request.result as UploadItem), ...changes };
        store.put(next);
      };
      return () => next;
    });
  },
  removeItem: (id) => del('items', [id]),
  addDropped: (photo) => put('dropped', photo.id, photo),
  removeDropped: (id) => del('dropped', [id]),
};

export const videoRecords: VideoDeps['records'] = {
  list: () => all<VideoRecord>('videos'),
  put: (record) => put('videos', record.id, record),
  remove: (id) => del('videos', [id]),
};

export async function addBlob(blob: Blob): Promise<string> {
  const key = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
  await put('blobs', key, { key, blob, createdAt: Date.now() } satisfies StoredBlob);
  return key;
}

export async function getBlob(key: string): Promise<Blob | null> {
  return (await get<StoredBlob>('blobs', key))?.blob ?? null;
}

export const removeBlobs = (keys: string[]) => del('blobs', keys);

// Files left behind by a page that was closed between two steps. Only old ones: another
// tab may be adding a file right now.
export async function removeOrphans(): Promise<void> {
  if (!(await persistent())) return;
  const items = await all<UploadItem>('items');
  const used = new Set(
    items.flatMap((item) => [item.originalKey, item.prepared?.thumbKey, item.prepared?.previewKey]),
  );
  const blobs = await all<StoredBlob>('blobs');
  await removeBlobs(
    blobs.filter((entry) => !used.has(entry.key) && Date.now() - entry.createdAt > ORPHAN_AGE_MS).map((entry) => entry.key),
  );
}
