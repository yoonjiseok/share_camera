// The photos chosen for a gathering, held while the user confirms them. Memory only: after
// a reload the confirm screen asks to choose again.
let selection: { gatheringId: string; files: File[] } | null = null;
const listeners = new Set<() => void>();

export function setSelection(gatheringId: string, files: File[] | null): void {
  selection = files ? { gatheringId, files } : null;
  listeners.forEach((listener) => listener());
}

export function getSelection(gatheringId: string): File[] | null {
  return selection?.gatheringId === gatheringId ? selection.files : null;
}

export function subscribeSelection(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

// How far the previews of the chosen photos are. A tile is undefined until it is made (null
// when the file cannot be opened); photos the user took out are not waited for.
export function previewProgress(count: number, removed: ReadonlySet<number>, tiles: readonly (string | null | undefined)[]) {
  let total = 0;
  let done = 0;
  for (let index = 0; index < count; index += 1) {
    if (removed.has(index)) continue;
    total += 1;
    if (tiles[index] !== undefined) done += 1;
  }
  return { done, total, ready: done === total };
}
