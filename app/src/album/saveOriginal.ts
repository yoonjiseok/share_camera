import { File, Paths } from 'expo-file-system';
import * as MediaLibrary from 'expo-media-library/legacy';

// Saves one original file to the phone's photo library. `url` is a short-lived address:
// never log it.
export async function saveOriginal(url: string, fileName: string): Promise<void> {
  const target = new File(Paths.cache, fileName);
  if (target.exists) target.delete();
  let file = await File.downloadFileAsync(url, target);
  try {
    // The photo library goes by the file extension, so name the file after its real type.
    const extension = sniffExtension(await file.bytes());
    if (!fileName.endsWith(`.${extension}`)) {
      const renamed = new File(Paths.cache, fileName.replace(/\.[a-z0-9]+$/i, `.${extension}`));
      if (renamed.exists) renamed.delete();
      file.move(renamed);
      file = renamed;
    }
    await MediaLibrary.saveToLibraryAsync(file.uri);
  } finally {
    try {
      file.delete();
    } catch {
      // Already gone.
    }
  }
}

function sniffExtension(bytes: Uint8Array): string {
  const ascii = (from: number, to: number) => String.fromCharCode(...bytes.slice(from, to));
  if (ascii(4, 8) === 'ftyp') return 'heic';
  if (ascii(1, 4) === 'PNG') return 'png';
  if (ascii(0, 4) === 'RIFF') return 'webp';
  return 'jpg';
}

// Asks for permission to add photos to the library (add-only; no read access).
export async function ensureSavePermission(): Promise<boolean> {
  const permission = await MediaLibrary.requestPermissionsAsync(true);
  return permission.granted;
}

// Keeps a copy of a photo taken with the app camera in the phone's library.
export async function saveLocalFileToLibrary(uri: string): Promise<void> {
  await MediaLibrary.saveToLibraryAsync(uri);
}
