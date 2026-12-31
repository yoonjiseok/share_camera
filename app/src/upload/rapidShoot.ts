import { useSyncExternalStore } from 'react';

import { pickFiles } from '../importing/pickFiles';
import { Alert } from '../ui/alert';
import { addPhotos } from './addPhotos';
import { createRapidShoot, type RapidSession } from './rapid';
import { addVideos } from './video/addVideos';
import { isVideoFile, VIDEO_NOT_ALLOWED_TEXT } from './video/caps';

// The browser side of rapid shooting. One session for the whole site, so that it stays up
// while the screen underneath changes.
export const rapidShoot = createRapidShoot({
  openCamera: (onFiles) => pickFiles('camera', onFiles),
  isVideo: isVideoFile,
  videoNotAllowed: () => Alert.alert(VIDEO_NOT_ALLOWED_TEXT),
  addPhotos: (gatheringId, files) => addPhotos(gatheringId, files, 'camera'),
  addVideos: (gatheringId, files, videos) => addVideos(gatheringId, files, 'camera', videos),
  createUrl: (file) => URL.createObjectURL(file),
  revokeUrl: (url) => URL.revokeObjectURL(url),
});

export function useRapidSession(): RapidSession | null {
  return useSyncExternalStore(rapidShoot.subscribe, rapidShoot.getSnapshot, rapidShoot.getSnapshot);
}
