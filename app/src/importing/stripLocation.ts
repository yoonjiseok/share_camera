import { File, Paths } from 'expo-file-system';

import { UploadError } from '../upload/errors';
import { removeGpsMetadata } from './exifGps';

// THE one place where location is removed from an imported photo before upload.
// Reads the file, wipes GPS data in place (see exifGps.ts: no re-encoding, same size),
// and writes the result to an app-owned file. The source file is never modified.
// Throws UploadError('LOCATION') when it cannot be sure the location is gone.
export async function stripLocationToFile(sourceUri: string, extension: string): Promise<string> {
  let bytes: Uint8Array;
  try {
    bytes = await new File(sourceUri).bytes();
  } catch {
    throw new UploadError('FILE');
  }
  if (!removeGpsMetadata(bytes).ok) throw new UploadError('LOCATION');
  try {
    const name = `import-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}.${extension}`;
    const out = new File(Paths.document, name);
    out.create({ overwrite: true });
    out.write(bytes);
    return out.uri;
  } catch {
    throw new UploadError('FILE');
  }
}
