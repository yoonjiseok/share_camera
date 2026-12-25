import AsyncStorage from '@react-native-async-storage/async-storage';
import { useSyncExternalStore } from 'react';

// Device-local preferences. Not synced to the server.
export type AppSettings = {
  // Upload over mobile data. Off: uploads wait for Wi-Fi.
  allowCellular: boolean;
  // Also keep photos taken with the app camera in the phone's photo library.
  saveToLibrary: boolean;
};

const KEY = 'sharecamera.settings';
const DEFAULTS: AppSettings = { allowCellular: true, saveToLibrary: true };

let current: AppSettings = DEFAULTS;
let loading: Promise<AppSettings> | null = null;
const listeners = new Set<() => void>();

export function loadAppSettings(): Promise<AppSettings> {
  loading ??= AsyncStorage.getItem(KEY)
    .then((raw) => {
      if (raw) current = { ...DEFAULTS, ...(JSON.parse(raw) as Partial<AppSettings>) };
      listeners.forEach((listener) => listener());
      return current;
    })
    .catch(() => current);
  return loading;
}

export async function updateAppSettings(changes: Partial<AppSettings>): Promise<void> {
  await loadAppSettings();
  current = { ...current, ...changes };
  listeners.forEach((listener) => listener());
  await AsyncStorage.setItem(KEY, JSON.stringify(current));
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  void loadAppSettings();
  return () => listeners.delete(listener);
}

export function useAppSettings(): AppSettings {
  return useSyncExternalStore(subscribe, () => current, () => current);
}
