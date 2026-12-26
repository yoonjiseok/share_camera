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
