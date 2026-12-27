import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { serverMessage } from '../api/errors';
import { files, keepAwake, lock, network, videoLock, videoPut } from './platform';
import { createUploadQueue, type QueueSnapshot } from './queue';
import { removeOrphans, storage, videoRecords } from './store';
import { createVideoUploader, type VideoSnapshot } from './video/uploader';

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

// And the one video uploader, which keeps its files in memory.
export const videoUploader = createVideoUploader({
  api: {
    start: api.startVideo,
    partUrls: api.getPartUrls,
    parts: api.listParts,
    complete: api.completeVideo,
    remove: api.removePhoto,
  },
  put: videoPut,
  records: videoRecords,
  online: network.online,
  lock: videoLock,
  setTimer: (run, ms) => {
    const timer = setTimeout(run, ms);
    return () => clearTimeout(timer);
  },
  now: Date.now,
  keepAwake,
  message: serverMessage,
  onUploaded: (gatheringId) => uploadedListeners.forEach((listener) => listener(gatheringId, true)),
});

// Sends what is waiting for this user, now and whenever the connection or the page comes
// back. Returns a function that stops listening.
export function startUploads(userId: string): () => void {
  const wake = () => {
    void uploadQueue.wake();
    videoUploader.wake();
  };
  const offline = () => void uploadQueue.drain();
  void videoUploader.setOwner(userId);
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
    void videoUploader.setOwner(null);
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

export function useVideoUploads(): VideoSnapshot {
  return useSyncExternalStore(videoUploader.subscribe, videoUploader.getSnapshot, videoUploader.getSnapshot);
}
