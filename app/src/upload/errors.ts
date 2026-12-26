// Failures of the browser side of an upload. `code` is read by the queue:
// UPLOAD_PUT is retried; DECODE drops the photo with a message; the rest wait for the user.
export type UploadErrorCode = 'FILE' | 'FORMAT' | 'LOCATION' | 'SIZE' | 'DECODE' | 'QUOTA' | 'UPLOAD_PUT';

export class UploadError extends Error {
  constructor(readonly code: UploadErrorCode) {
    super(code);
    this.name = 'UploadError';
  }
}
