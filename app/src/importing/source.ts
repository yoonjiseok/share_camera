import * as ImagePicker from 'expo-image-picker';
import * as MediaLibrary from 'expo-media-library/legacy';
import { Platform } from 'react-native';

import { UploadError } from '../upload/errors';
import { stripLocationToFile } from './stripLocation';
import { extensionOf, isInWindow, mimeTypeOf, parseExifDate, type Candidate, type CandidateResult, type TimeWindow } from './candidates';

// iPhone: the app finds photos taken during the gathering by itself ("scan").
// Android: the user picks in the system photo picker ("pick"); the app never asks for
// access to the whole library (READ_MEDIA_IMAGES is not requested).
export const importMode: 'scan' | 'pick' = Platform.OS === 'ios' ? 'scan' : 'pick';

async function scanLibrary(window: TimeWindow): Promise<CandidateResult> {
  const permission = await MediaLibrary.requestPermissionsAsync(false, ['photo']);
  if (!permission.granted) return { status: 'denied' };
  const page = await MediaLibrary.getAssetsAsync({
    mediaType: 'photo',
    createdAfter: window.from,
    createdBefore: window.to,
    sortBy: [[MediaLibrary.SortBy.creationTime, true]],
    first: 500,
  });
  const candidates = page.assets
    // Screenshots are not gathering photos.
    .filter((asset) => !asset.mediaSubtypes?.includes('screenshot'))
    .map<Candidate>((asset) => ({
      key: asset.id,
      previewUri: asset.uri,
      sourceUri: null,
      fileName: asset.filename,
      takenAt: new Date(asset.creationTime).toISOString(),
      inWindow: true,
    }));
  return { status: 'ok', candidates };
}

async function pickFromSystemPicker(window: TimeWindow): Promise<CandidateResult> {
  // The Android photo picker hands over copies without location data. No option that
  // would include location is used.
  const result = await ImagePicker.launchImageLibraryAsync({
    mediaTypes: ['images'],
    allowsMultipleSelection: true,
    allowsEditing: false,
    quality: 1,
    exif: true,
  });
  if (result.canceled) return { status: 'cancelled' };
  const candidates = result.assets.map<Candidate>((asset, index) => {
    const exif = asset.exif as { DateTimeOriginal?: string; DateTime?: string } | null | undefined;
    const takenAt = parseExifDate(exif?.DateTimeOriginal ?? exif?.DateTime);
    return {
      key: asset.assetId ?? `${index}-${asset.uri}`,
      previewUri: asset.uri,
      sourceUri: asset.uri,
      fileName: asset.fileName ?? asset.uri,
      takenAt,
      inWindow: isInWindow(takenAt, window),
    };
  });
  return { status: 'ok', candidates };
}

export function loadCandidates(window: TimeWindow): Promise<CandidateResult> {
  return importMode === 'scan' ? scanLibrary(window) : pickFromSystemPicker(window);
}

// Turns a confirmed candidate into an app-owned file that is safe to upload.
export async function toUploadFile(candidate: Candidate): Promise<{ uri: string; mimeType: string }> {
  let sourceUri = candidate.sourceUri;
  if (!sourceUri) {
    // iPhone: fetch the full original (from iCloud when it is not on the device).
    const info = await MediaLibrary.getAssetInfoAsync(candidate.key, { shouldDownloadFromNetwork: true });
    sourceUri = info.localUri ?? null;
  }
  if (!sourceUri) throw new UploadError('FILE');
  const uri = await stripLocationToFile(sourceUri, extensionOf(candidate.fileName));
  return { uri, mimeType: mimeTypeOf(candidate.fileName) };
}
