import { UploadError } from '../upload/errors';
import { removeGpsMetadata } from './exifGps';

// Browser preview version of stripLocation.ts: same GPS removal, result kept as a blob: URL.
export async function stripLocationToFile(sourceUri: string, _extension: string): Promise<string> {
  let blob: Blob;
  let bytes: Uint8Array<ArrayBuffer>;
  try {
    blob = await (await fetch(sourceUri)).blob();
    bytes = new Uint8Array(await blob.arrayBuffer());
  } catch {
    throw new UploadError('FILE');
  }
  if (!removeGpsMetadata(bytes).ok) throw new UploadError('LOCATION');
  return URL.createObjectURL(new Blob([bytes], { type: blob.type }));
}
