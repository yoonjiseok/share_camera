import { downloadZip } from 'client-zip';
import { useSyncExternalStore } from 'react';

import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Photo } from '../api/types';
import { canShare, download, toFiles } from './handOver';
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
