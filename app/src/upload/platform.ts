import AsyncStorage from '@react-native-async-storage/async-storage';
import * as BackgroundTask from 'expo-background-task';
import * as Crypto from 'expo-crypto';
import { File, Paths } from 'expo-file-system';
import { manipulateAsync, SaveFormat } from 'expo-image-manipulator';
import * as Network from 'expo-network';
import * as TaskManager from 'expo-task-manager';
import { Image } from 'react-native';

import { PREVIEW_EDGE, THUMB_EDGE } from '../constants';
import { UploadError } from './errors';
import type { PreparedFiles, QueueDeps, UploadItem } from './queue';

// Native side of the upload queue. The browser preview uses platform.web.ts.

const STORAGE_KEY = 'sharecamera.uploadQueue';
const BACKGROUND_TASK = 'sharecamera.uploadQueue';

const exists = (uri: string) => {
  try {
    return new File(uri).exists;
  } catch {
    return false;
  }
};

// Originals live in the app's documents folder, whose absolute path can change after an
// app update on iOS. Stored paths are re-pointed at the current folder by file name.
function relocate(uri: string): string {
  if (exists(uri)) return uri;
  const moved = new File(Paths.document, uri.slice(uri.lastIndexOf('/') + 1));
  return moved.exists ? moved.uri : uri;
}

export const storage: QueueDeps['storage'] = {
  async load() {
    const raw = await AsyncStorage.getItem(STORAGE_KEY);
    const items = raw ? (JSON.parse(raw) as UploadItem[]) : [];
    return items.map((item) => {
      const { prepared } = item;
      // The downscaled copies sit in the cache folder and may have been cleared: make them again.
      const copiesGone = prepared && !(exists(prepared.thumbUri) && exists(prepared.previewUri));
      return { ...item, originalUri: relocate(item.originalUri), prepared: copiesGone ? undefined : prepared };
    });
  },
  save: (items) => AsyncStorage.setItem(STORAGE_KEY, JSON.stringify(items)),
};

async function downscale(uri: string, width: number, height: number, edge: number, compress: number) {
  const scale = Math.min(1, edge / Math.max(width, height));
  const resize = width >= height ? { width: Math.round(width * scale) } : { height: Math.round(height * scale) };
  const result = await manipulateAsync(uri, [{ resize }], { compress, format: SaveFormat.JPEG });
  return result.uri;
}

function toHex(buffer: ArrayBuffer): string {
  return Array.from(new Uint8Array(buffer), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

export const files: QueueDeps['files'] = {
  async prepare(item): Promise<PreparedFiles> {
    try {
      // The hash covers the exact bytes that are uploaded; the original is never re-encoded.
      const bytes = await new File(item.originalUri).bytes();
      const contentHash = toHex(await Crypto.digest(Crypto.CryptoDigestAlgorithm.SHA256, bytes));
      const { width, height } = await Image.getSize(item.originalUri);
      const [thumbUri, previewUri] = [
        await downscale(item.originalUri, width, height, THUMB_EDGE, 0.7),
        await downscale(item.originalUri, width, height, PREVIEW_EDGE, 0.85),
      ];
      return { thumbUri, previewUri, contentHash, byteSize: bytes.byteLength, width, height };
    } catch {
      throw new UploadError('FILE');
    }
  },

  async put(url, uri, contentType) {
    let status: number;
    try {
      // iOS: a background URL session keeps the transfer going while the app is suspended.
      const result = await new File(uri).upload(url, {
        httpMethod: 'PUT',
        headers: { 'Content-Type': contentType },
        sessionType: 'background',
      });
      status = result.status;
    } catch {
      throw new UploadError('UPLOAD_PUT');
    }
    if (status < 200 || status >= 300) throw new UploadError('UPLOAD_PUT');
  },

  async remove(uris) {
    for (const uri of uris) {
      try {
        const file = new File(uri);
        if (file.exists) file.delete();
      } catch {
        // Already gone.
      }
    }
  },
};

export const network: QueueDeps['network'] = {
  async get() {
    const state = await Network.getNetworkStateAsync();
    return {
      online: state.isConnected === true && state.isInternetReachable !== false,
      cellular: state.type === Network.NetworkStateType.CELLULAR,
    };
  },
};

export function onNetworkChange(listener: () => void): () => void {
  const subscription = Network.addNetworkStateListener(listener);
  return () => subscription.remove();
}

// Lets the OS wake the app now and then to finish the queue after it was closed.
// Must be called at module load (global scope), before the app renders.
export function registerBackgroundDrain(drain: () => Promise<void>): void {
  TaskManager.defineTask(BACKGROUND_TASK, async () => {
    try {
      await drain();
      return BackgroundTask.BackgroundTaskResult.Success;
    } catch {
      return BackgroundTask.BackgroundTaskResult.Failed;
    }
  });
  void BackgroundTask.registerTaskAsync(BACKGROUND_TASK, { minimumInterval: 15 }).catch(() => {
    // Background tasks are unavailable (e.g. simulator, restricted by the user).
  });
}
