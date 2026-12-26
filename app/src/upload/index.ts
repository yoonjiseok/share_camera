import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { files, lock, network } from './platform';
import { createUploadQueue, type QueueSnapshot } from './queue';
import { removeOrphans, storage } from './store';

type UploadedListener = (gatheringId: string, added: boolean) => void;
const uploadedListeners = new Set<UploadedListener>();

// The site's single upload queue.
export const uploadQueue = createUploadQueue({
  storage,
  files,
  network,
  lock,
  api: {
    startUpload: api.startUpload,
    completeUpload: api.completeUpload,
    checkAccess: api.getGathering,
  },
  // Sorts in the order the photos were queued.
  newId: () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`,
  now: Date.now,
  setTimer: (run, ms) => {
    const timer = setTimeout(run, ms);
    return () => clearTimeout(timer);
  },
  onUploaded: (gatheringId, added) => uploadedListeners.forEach((listener) => listener(gatheringId, added)),
});

// Sends what is waiting for this user, now and whenever the connection or the page comes
// back. Returns a function that stops listening.
export function startUploads(userId: string): () => void {
  const wake = () => void uploadQueue.wake();
  const offline = () => void uploadQueue.drain();
  const visible = () => document.visibilityState === 'visible' && wake();
  window.addEventListener('online', wake);
  window.addEventListener('offline', offline);
  document.addEventListener('visibilitychange', visible);
  let stopped = false;
  void removeOrphans()
    .catch(() => {})
    .then(async () => {
      if (stopped) return;
      await uploadQueue.setOwner(userId);
      await uploadQueue.drain();
    });
  return () => {
    stopped = true;
    // Signed out, or the login expired: nothing more is sent until someone signs in.
    void uploadQueue.setOwner(null);
    window.removeEventListener('online', wake);
    window.removeEventListener('offline', offline);
    document.removeEventListener('visibilitychange', visible);
  };
}

// `added` is false when the room already had the photo (same content), so nothing new appeared.
export function onPhotoUploaded(listener: UploadedListener): () => void {
  uploadedListeners.add(listener);
  return () => uploadedListeners.delete(listener);
}

export function useUploadQueue(): QueueSnapshot {
  return useSyncExternalStore(uploadQueue.subscribe, uploadQueue.getSnapshot, uploadQueue.getSnapshot);
}
