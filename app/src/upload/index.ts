import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { loadAppSettings } from '../settings/appSettings';
import { files, network, onNetworkChange, registerBackgroundDrain, storage } from './platform';
import { createUploadQueue, type QueueSnapshot } from './queue';

type UploadedListener = (gatheringId: string, added: boolean) => void;
const uploadedListeners = new Set<UploadedListener>();

// The app's single upload queue.
export const uploadQueue = createUploadQueue({
  storage,
  files,
  network,
  api,
  allowCellular: async () => (await loadAppSettings()).allowCellular,
  newId: () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`,
  now: Date.now,
  setTimer: (run, ms) => {
    const timer = setTimeout(run, ms);
    return () => clearTimeout(timer);
  },
  onUploaded: (gatheringId, added) => uploadedListeners.forEach((listener) => listener(gatheringId, added)),
});

registerBackgroundDrain(uploadQueue.drain);
onNetworkChange(() => void uploadQueue.drain());

// `added` is false when the room already had the photo (same content), so nothing new appeared.
export function onPhotoUploaded(listener: UploadedListener): () => void {
  uploadedListeners.add(listener);
  return () => uploadedListeners.delete(listener);
}

export function useUploadQueue(): QueueSnapshot {
  return useSyncExternalStore(uploadQueue.subscribe, uploadQueue.getSnapshot, uploadQueue.getSnapshot);
}
