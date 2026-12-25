import type { Ref } from 'react';

export type Facing = 'back' | 'front';
export type Flash = 'off' | 'on' | 'auto';

// A photo that was just taken: an app-owned file, ready for the upload queue.
export type Captured = { uri: string; mimeType: string };

export type CameraHandle = {
  capture(): Promise<Captured>;
  setZoom(zoom: number): void;
};

export type CameraCapabilities = { hasFlash: boolean; zoomSteps: number[] };

export type CameraPreviewProps = {
  ref: Ref<CameraHandle>;
  facing: Facing;
  flash: Flash;
  active: boolean;
  onCapabilities: (capabilities: CameraCapabilities) => void;
};

// Pulls the invite code out of a scanned or pasted invite link (…/i/{code}).
export function inviteCodeFromLink(value: string): string | null {
  const match = value.trim().match(/\/i\/([A-Za-z0-9_-]{1,64})(?:[/?#]|$)/);
  return match ? match[1] : null;
}
