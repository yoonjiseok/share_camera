import { downloadZip } from 'client-zip';
import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Photo } from '../api/types';
import { Alert } from '../ui/alert';
import { isViewable } from './limit';
import { createSaveJob, fileName, type SaveDeps, type SaveFile, type SaveState } from './saveJob';

// Browser side of saving originals.

function download(blob: Blob, name: string): void {
  const href = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = href;
  link.download = name;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(href), 60_000);
}

async function fetchBlob(url: string): Promise<Blob> {
  const response = await fetch(url);
  if (!response.ok) throw new Error('download failed');
  return response.blob();
}

const toFiles = (files: SaveFile[]) => files.map((file) => new File([file.blob], file.name, { type: file.blob.type }));

const deps: SaveDeps = {
  // Short-lived addresses: never logged or kept.
  getUrl: async (photoId) => (await api.getOriginalUrl(photoId)).url,
  fetchBlob,
  canShare: (files) =>
    // Desktop browsers can share too, but there a download is what people expect.
    window.matchMedia('(pointer: coarse)').matches && (navigator.canShare?.({ files: toFiles(files) }) ?? false),
  share: (files) => navigator.share({ files: toFiles(files) }),
  zip: (files) => downloadZip(files.map((file) => ({ name: file.name, input: file.blob }))).blob(),
  download,
  errorMessage,
};

const job = createSaveJob(deps);

export const deliverSave = () => job.deliver();
export const closeSave = () => job.close();
export function useSaveState(): SaveState {
  return useSyncExternalStore(job.subscribe, job.getSnapshot, job.getSnapshot);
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
// Locked photos of other people are skipped.
export function saveMany(targets: Photo[] | { gatheringId: string }): void {
  void job.start(async () =>
    (Array.isArray(targets) ? targets : await loadAllPhotos(targets.gatheringId)).filter(isViewable),
  );
}

// One photo, straight to a download.
export async function saveOne(photo: Photo): Promise<void> {
  try {
    const blob = await fetchBlob(await deps.getUrl(photo.id));
    download(blob, await fileName(photo, 0, blob));
    Alert.alert('원본으로 저장했어요');
  } catch (error) {
    Alert.alert('저장하지 못했어요', errorMessage(error));
  }
}
