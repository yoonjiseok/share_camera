// Browser preview only: there are no push notifications. Screens still reload on focus.
import type { PushTarget } from './target';

export async function registerPush(): Promise<void> {}

export async function unregisterPush(): Promise<void> {}

export function subscribePush(_handlers: {
  onOpen: (target: PushTarget) => void;
  onForeground: () => void;
}): () => void {
  return () => {};
}
