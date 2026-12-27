import type { VideoState } from '../api/types';
import type { UploadStatus } from './status';

// Shooting one photo after another. Each photo is queued as it arrives and the camera is
// asked for again at once. Browsers often refuse to open it without a tap, and do not say
// so: the sheet with the next-shot button stays up until the user stops.

// How many of the last shots are shown.
export const SHOWN_SHOTS = 4;

export type ShootOptions = {
  gatheringId: string;
  // The room's video figures, when the gathering takes videos.
  videos?: VideoState;
  // Run when the user stops after at least one photo.
  onStop?: () => void;
};

export type Shot = { id: number; url: string };

export type RapidSession = {
  gatheringId: string;
  taken: number;
  // Shots not yet in the upload queue.
  preparing: number;
  refused: number;
  // The last few, oldest first.
  shots: Shot[];
};

export type RapidDeps = {
  // Must be called straight from a tap to be sure the camera opens.
  openCamera(onFiles: (files: File[]) => void): void;
  isVideo(file: File): boolean;
  videoNotAllowed(): void;
  // Resolves with how many were refused (the user has been told).
  addPhotos(gatheringId: string, files: File[]): Promise<number>;
  addVideos(gatheringId: string, files: File[], videos: VideoState): Promise<void>;
  createUrl(file: File): string;
  revokeUrl(url: string): void;
  // Runs `run` after the sheet has gone.
  afterClose(run: () => void): void;
};

export function createRapidShoot(deps: RapidDeps) {
  let session: RapidSession | null = null;
  let options: ShootOptions | null = null;
  // Grows with every new session: work of an earlier one is not counted.
  let generation = 0;
  let nextShot = 0;
  const listeners = new Set<() => void>();

  function publish(next: RapidSession | null) {
    session = next;
    listeners.forEach((listener) => listener());
  }

  function end() {
    session?.shots.forEach((shot) => deps.revokeUrl(shot.url));
    generation += 1;
    options = null;
    publish(null);
  }

  function open(wanted: ShootOptions) {
    deps.openCamera((files) => received(wanted, files));
  }

  // A cancelled camera reports nothing here, so the session stays as it is.
  function received(wanted: ShootOptions, files: File[]) {
    const { gatheringId, videos } = wanted;
    // Some camera apps offer video whatever was asked for.
    const clips = files.filter(deps.isVideo);
    if (clips.length > 0 && !videos) return deps.videoNotAllowed();
    const photos = files.filter((file) => !deps.isVideo(file));
    const addClips = () => (videos && clips.length > 0 ? deps.addVideos(gatheringId, clips, videos) : Promise.resolve());
    if (photos.length === 0) {
      void addClips().finally(() => {
        if (!session) wanted.onStop?.();
      });
      return;
    }

    if (session && session.gatheringId !== gatheringId) end();
    options = wanted;
    const current = session ?? { gatheringId, taken: 0, preparing: 0, refused: 0, shots: [] };
    const shots = [...current.shots, ...photos.map((file) => ({ id: (nextShot += 1), url: deps.createUrl(file) }))];
    shots.splice(0, shots.length - SHOWN_SHOTS).forEach((shot) => deps.revokeUrl(shot.url));
    publish({
      ...current,
      taken: current.taken + photos.length,
      preparing: current.preparing + photos.length,
      shots,
    });

    const mine = generation;
    const settled = (refused: number) => {
      if (mine !== generation || !session) return;
      publish({ ...session, preparing: session.preparing - photos.length, refused: session.refused + refused });
    };
    void deps.addPhotos(gatheringId, photos).then(settled, () => settled(photos.length));
    void addClips();
    // Once per shot, and before anything is awaited.
    open(wanted);
  }

  return {
    // The first shot, from the "사진 찍기" tap.
    start: open,
    // The next one, from the sheet's button.
    next(): void {
      if (options) open(options);
    },
    // "그만 찍기".
    stop(): void {
      const onStop = options?.onStop;
      end();
      if (onStop) deps.afterClose(onStop);
    },
    // The back button, or signing out: the user stays where they are.
    dismiss(): void {
      if (session) end();
    },
    subscribe(listener: () => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: (): RapidSession | null => session,
  };
}

// The progress line. `status`: the upload queue for this gathering.
export function rapidStatusText(
  { taken, preparing, refused }: Pick<RapidSession, 'taken' | 'preparing' | 'refused'>,
  status: UploadStatus,
): string {
  const queued = status.kind === 'idle' || status.kind === 'failed' ? 0 : status.count;
  const pending = preparing + queued;
  const parts = [`${taken}장 찍었어요`];
  if (pending > 0) {
    parts.push(status.kind === 'offline' ? `인터넷이 연결되면 ${pending}장을 올려요` : `${pending}장 올리는 중`);
  }
  if (status.kind === 'failed') parts.push(`${status.count}장은 올리지 못했어요`);
  if (refused > 0) parts.push(`${refused}장은 올리지 않았어요`);
  if (parts.length === 1) parts.push('모두 올렸어요');
  return parts.join(' · ');
}
