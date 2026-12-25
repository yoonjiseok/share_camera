// Failures raised by the device side of an upload. `code` is read by the queue:
// FILE and LOCATION are final, UPLOAD_PUT is retried.
export class UploadError extends Error {
  constructor(readonly code: 'FILE' | 'LOCATION' | 'UPLOAD_PUT') {
    super(code);
    this.name = 'UploadError';
  }
}
