// A browser may close an IndexedDB connection on its own (Safari does, after a while in the
// background).

// The smallest IndexedDB the store needs: one value per store, synchronous inside.
function fakeIndexedDb() {
  const data = new Map<string, Map<string, unknown>>();
  const connections: { closed: boolean; onclose?: () => void }[] = [];
  const open = () => {
    const connection = {
      closed: false,
      onclose: undefined as (() => void) | undefined,
      onversionchange: undefined,
      close() {},
      transaction(name: string) {
        if (connection.closed) throw Object.assign(new Error('closing'), { name: 'InvalidStateError' });
        const rows = data.get(name) ?? data.set(name, new Map()).get(name)!;
        const transaction: Record<string, unknown> = {
          objectStore: () => ({
            getAll: () => ({ result: [...rows.values()] }),
            get: (key: string) => ({ result: rows.get(key) }),
            put: (value: { id?: string; key?: string }) => rows.set((value.id ?? value.key)!, value),
            delete: (key: string) => rows.delete(key),
          }),
        };
        void Promise.resolve().then(() => (transaction.oncomplete as () => void)?.());
        return transaction;
      },
    };
    connections.push(connection);
    const request: Record<string, unknown> = { result: connection };
    void Promise.resolve().then(() => (request.onsuccess as () => void)());
    return request;
  };
  return { factory: { open }, connections };
}

const item = { id: 'a', userId: 'u1' } as never;

async function load() {
  jest.resetModules();
  const fake = fakeIndexedDb();
  Object.defineProperty(globalThis, 'indexedDB', { value: fake.factory, configurable: true });
  // eslint-disable-next-line @typescript-eslint/no-require-imports
  return { ...fake, store: require('./store') as typeof import('./store') };
}

it('reopens after the browser reported the connection closed', async () => {
  const { store, connections } = await load();
  await store.storage.addItem(item);
  connections[0].closed = true;
  connections[0].onclose?.();

  await expect(store.storage.load()).resolves.toMatchObject({ items: [item] });
  expect(connections).toHaveLength(2);
});

it('reopens when a closed connection is only found out on use', async () => {
  const { store, connections } = await load();
  await store.storage.addItem(item);
  connections[0].closed = true;

  await expect(store.storage.load()).resolves.toMatchObject({ items: [item] });
  expect(connections).toHaveLength(2);
});
