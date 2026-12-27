// The browser's back button closes what is open on top of a page (viewer, sheet, prompt).
//
// Each open layer is one history entry on the same address, counted in `history.state`.
// The history is brought in step with the open layers a moment after a change, so one sheet
// replacing another adds and removes nothing. The listener is registered before the router's and
// keeps these entries from it.

type BackWindow = Pick<Window, 'history' | 'location' | 'addEventListener' | 'setTimeout'>;
type Layer = { close: () => void };

const depthOf = (state: unknown) => (state as { overlay?: number } | null)?.overlay ?? 0;

export function createBackStack(win: BackWindow) {
  const layers: Layer[] = [];
  let address = '';
  // Waiting for the popstate of our own `go`.
  let going = false;
  let scheduled = false;
  const waiting: (() => void)[] = [];

  function sync() {
    scheduled = false;
    if (going) return;
    const have = depthOf(win.history.state);
    if (layers.length > have) {
      address = win.location.href;
      for (let depth = have + 1; depth <= layers.length; depth += 1) {
        win.history.pushState({ ...(win.history.state as object), overlay: depth }, '');
      }
    } else if (layers.length < have) {
      going = true;
      win.history.go(layers.length - have);
    }
    if (!going) for (const run of waiting.splice(0)) run();
  }

  function schedule() {
    if (scheduled) return;
    scheduled = true;
    win.setTimeout(sync, 0);
  }

  win.addEventListener(
    'popstate',
    (event) => {
      const depth = depthOf(win.history.state);
      if (going) {
        going = false;
        event.stopImmediatePropagation();
        schedule();
      } else if (depth < layers.length) {
        // Back was pressed. When it also left the page, the router must hear of it.
        if (win.location.href === address) event.stopImmediatePropagation();
        for (const layer of layers.slice(depth).reverse()) layer.close();
        schedule();
      } else if (depth > layers.length) {
        // An entry left behind by a navigation made while something was open.
        event.stopImmediatePropagation();
        win.history.back();
      }
    },
    true,
  );

  return {
    // Runs `run` once the history is in step with the open layers: navigating while an entry
    // is still being taken back would be undone by it.
    whenSettled(run: () => void): void {
      waiting.push(run);
      schedule();
    },
    // Returns the function that takes the layer away again.
    add(close: () => void): () => void {
      const layer = { close };
      layers.push(layer);
      schedule();
      return () => {
        const at = layers.indexOf(layer);
        if (at < 0) return;
        layers.splice(at, 1);
        schedule();
      };
    },
  };
}
