import { createBackStack } from './backStack';

// A browser history: entries with a state and an address; going back is asynchronous.
function browser() {
  const entries: { state: unknown; href: string }[] = [{ state: { id: 'home' }, href: '/' }, { state: { id: 'a' }, href: '/a' }];
  let at = 1;
  const listeners: { run: (event: { stopImmediatePropagation(): void }) => void; capture: boolean }[] = [];
  // What the router, listening after us, gets to see.
  const router: string[] = [];
  const go = (delta: number) =>
    void Promise.resolve().then(() => {
      at += delta;
      let stopped = false;
      const event = { stopImmediatePropagation: () => (stopped = true) };
      for (const listener of listeners) listener.run(event);
      if (!stopped) router.push(entries[at].href);
    });
  const win = {
    location: { get href() { return entries[at].href; } },
    history: {
      get state() { return entries[at].state; },
      pushState(state: unknown, _title: string, href?: string) {
        entries.splice(at + 1, entries.length, { state, href: href ?? entries[at].href });
        at += 1;
      },
      go,
      back: () => go(-1),
    },
    addEventListener: (_type: string, run: never, capture: boolean) => listeners.push({ run, capture }),
    setTimeout: (run: () => void) => setTimeout(run, 0),
  };
  const settle = () => new Promise((resolve) => setTimeout(resolve, 20));
  return { win, router, settle, depth: () => at, entries, userBack: () => go(-1) };
}

function setup() {
  const fake = browser();
  const stack = createBackStack(fake.win as never);
  const open: string[] = [];
  const show = (name: string) => {
    open.push(name);
    const remove = stack.add(() => close());
    function close() {
      open.splice(open.indexOf(name), 1);
      remove();
    }
    return close;
  };
  return { ...fake, open, show };
}

it('closes what is open, the topmost first, without the router seeing it', async () => {
  const { show, open, settle, userBack, router, depth } = setup();
  show('viewer');
  await settle();
  show('menu');
  await settle();
  expect(depth()).toBe(3);

  userBack();
  await settle();
  expect(open).toEqual(['viewer']);
  userBack();
  await settle();
  expect(open).toEqual([]);
  expect(depth()).toBe(1);
  expect(router).toEqual([]);

  // With nothing open, back is the router's again.
  userBack();
  await settle();
  expect(router).toEqual(['/']);
});

it('takes its history entry back when closed by other means', async () => {
  const { show, settle, router, depth } = setup();
  const close = show('sheet');
  await settle();
  close();
  await settle();
  expect(depth()).toBe(1);
  expect(router).toEqual([]);
});

it('adds nothing when one sheet replaces another', async () => {
  const { show, settle, depth } = setup();
  const close = show('more');
  await settle();
  close();
  show('report');
  await settle();
  expect(depth()).toBe(2);
});

it('takes both entries back when a viewer and the sheet over it close together', async () => {
  const { show, settle, depth } = setup();
  const viewer = show('viewer');
  await settle();
  const menu = show('menu');
  await settle();
  menu();
  viewer();
  await settle();
  expect(depth()).toBe(1);
});

it('steps over an entry that a navigation left behind', async () => {
  const { win, show, settle, userBack, router, depth } = setup();
  const close = show('sheet');
  await settle();
  // The page moved on while the sheet was open.
  win.history.pushState({ id: 'b' }, '', '/b');
  close();
  await settle();
  userBack();
  await settle();
  expect(depth()).toBe(1);
  expect(router).toEqual(['/a']);
});

it('runs what waits for a closed layer only after its entry is gone', async () => {
  const fake = browser();
  const stack = createBackStack(fake.win as never);
  const remove = stack.add(() => {});
  await fake.settle();
  let depth = 0;
  remove();
  stack.whenSettled(() => (depth = fake.depth()));
  await fake.settle();
  expect(depth).toBe(1);
});
