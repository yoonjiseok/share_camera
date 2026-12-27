import { downloadZip } from 'client-zip';
import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Photo } from '../api/types';
import { Alert } from '../ui/alert';
import { inKakaoTalk } from '../ui/kakao';
import { canShare, download, KAKAO_SAVE_HINT, KAKAO_SAVE_TITLE, toFiles } from './handOver';
import { isViewable } from './limit';
import { createSaveJob, type SaveDeps, type SaveState } from './saveJob';

// Browser side of saving originals.

async function fetchBlob(url: string): Promise<Blob> {
  const response = await fetch(url);
  if (!response.ok) throw new Error('download failed');
  return response.blob();
}

const deps: SaveDeps = {
  // Short-lived addresses: never logged or kept.
  getUrl: async (photoId) => (await api.getOriginalUrl(photoId)).url,
  fetchBlob,
  canShare,
  share: (files) => navigator.share({ files: toFiles(files) }),
  zip: (files) => downloadZip(files.map((file) => ({ name: file.name, input: file.blob }))).blob(),
  download,
  wait: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
  errorMessage,
};

const job = createSaveJob(deps);

export const deliverSave = () => job.deliver();
export const closeSave = () => job.close();
export function useSaveState(): SaveState {
  return useSyncExternalStore(job.subscribe, job.getSnapshot, job.getSnapshot);
}

// One video: the browser goes to its address and downloads it, nothing is held in memory.
// The window is opened inside the tap, before the address is asked for, so that it is not
// blocked and the page (with any upload under way) stays.
export function saveVideo(photoId: string): void {
  const tab = window.open('', '_blank');
  if (tab) tab.opener = null;
  api.getOriginalUrl(photoId).then(
    ({ url }) => {
      if (tab && !tab.closed) tab.location.replace(url);
      else window.location.assign(url);
      if (inKakaoTalk()) Alert.alert(KAKAO_SAVE_TITLE, KAKAO_SAVE_HINT);
    },
    (error) => {
      tab?.close();
      Alert.alert('저장하지 못했어요', errorMessage(error));
    },
  );
}

async function loadAllPhotos(gatheringId: string): Promise<Photo[]> {
  const all: Photo[] = [];
  let cursor: string | undefined;
  do {
    const page = await api.listPhotos(gatheringId, { cursor, limit: 100 });
    all.push(...page.photos);
    cursor = page.nextCursor ?? undefined;
  } while (cursor);
  return all;
}

// Saves the given photos, or every photo of a gathering. Progress is shown by SaveSheet.
// Locked photos of other people are skipped. `stillOpen`: photos may still be added.
export function saveMany(targets: Photo[] | { gatheringId: string; stillOpen?: boolean }): void {
  if (Array.isArray(targets) && targets.length === 1 && targets[0].mediaType === 'video') {
    return saveVideo(targets[0].id);
  }
  void job.start(
    async () => (Array.isArray(targets) ? targets : await loadAllPhotos(targets.gatheringId)).filter(isViewable),
    { soFar: !Array.isArray(targets) && targets.stillOpen },
  );
}
