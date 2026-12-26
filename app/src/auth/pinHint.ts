import type { User } from '../api/types';

// Whether the "set a password" line was closed in this browser. Only that flag is stored.
const KEY = 'sharecamera.pinHintDismissed';

type Store = Pick<Storage, 'getItem' | 'setItem'>;

// Storage can be missing or refuse (some private modes); the line then comes back.
const browserStore = (): Store | null => {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
};

export function pinHintDismissed(store: Store | null = browserStore()): boolean {
  try {
    return store?.getItem(KEY) === '1';
  } catch {
    return false;
  }
}

export function dismissPinHint(store: Store | null = browserStore()): void {
  try {
    store?.setItem(KEY, '1');
  } catch {
    // Not remembered; the line stays closed for this visit.
  }
}

// A participant with a password or a linked Kakao account already has a way back.
export function wantsPinHint(user: Pick<User, 'hasPin' | 'kakaoLinked'>, dismissed: boolean): boolean {
  return !dismissed && !user.hasPin && !user.kakaoLinked;
}
