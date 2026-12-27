import type { VideoState } from '../api/types';
import { createRapidShoot, rapidStatusText, SHOWN_SHOTS } from './rapid';

const photo = (name = 'image.jpg') => ({ name, type: 'image/jpeg' }) as File;
const clip = () => ({ name: 'clip.mov', type: 'video/quicktime' }) as File;
const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

function setup({ refused = 0 } = {}) {
  const cameras: ((files: File[]) => void)[] = [];
  const urls = new Set<string>();
  let made = 0;
  const deps = {
    openCamera: jest.fn((onFiles: (files: File[]) => void) => void cameras.push(onFiles)),
    isVideo: (file: File) => file.type.startsWith('video/'),
    videoNotAllowed: jest.fn(),
    addPhotos: jest.fn(async () => refused),
    addVideos: jest.fn(async () => {}),
    createUrl: () => {
      const url = `blob:${(made += 1)}`;
      urls.add(url);
      return url;
    },
    revokeUrl: (url: string) => void urls.delete(url),
    afterClose: (run: () => void) => run(),
  };
  const rapid = createRapidShoot(deps);
  // The camera opened last hands over these files.
  const shoot = (...files: File[]) => cameras[cameras.length - 1](files);
  return { rapid, deps, shoot, urls };
}

it('opens no sheet until a photo comes back', () => {
  const { rapid, deps } = setup();
  rapid.start({ gatheringId: 'g' });
  // Cancelled: the camera reports nothing.
  expect(deps.openCamera).toHaveBeenCalledTimes(1);
  expect(rapid.getSnapshot()).toBeNull();
});

it('queues each shot and asks for the camera again once per shot', async () => {
  const { rapid, deps, shoot } = setup();
  rapid.start({ gatheringId: 'g' });
  shoot(photo());
  expect(deps.addPhotos).toHaveBeenCalledTimes(1);
  expect(deps.openCamera).toHaveBeenCalledTimes(2);
  expect(rapid.getSnapshot()).toMatchObject({ gatheringId: 'g', taken: 1, preparing: 1 });
  shoot(photo());
  expect(deps.openCamera).toHaveBeenCalledTimes(3);
  await settle();
  expect(rapid.getSnapshot()).toMatchObject({ taken: 2, preparing: 0, refused: 0 });
});

it('stays open when the camera is cancelled, and the button opens it again', () => {
  const { rapid, deps, shoot } = setup();
  rapid.start({ gatheringId: 'g' });
  shoot(photo());
  // The reopened camera is cancelled or blocked: nothing comes back.
  expect(rapid.getSnapshot()).toMatchObject({ taken: 1 });
  rapid.next();
  expect(deps.openCamera).toHaveBeenCalledTimes(3);
  shoot(photo());
  expect(rapid.getSnapshot()).toMatchObject({ taken: 2 });
});

it('closes on stop, frees the previews and only then runs onStop', async () => {
  const { rapid, shoot, urls, deps } = setup();
  const onStop = jest.fn();
  rapid.start({ gatheringId: 'g', onStop });
  for (let i = 0; i < SHOWN_SHOTS + 3; i += 1) shoot(photo());
  expect(urls.size).toBe(SHOWN_SHOTS);
  expect(onStop).not.toHaveBeenCalled();
  rapid.stop();
  expect(rapid.getSnapshot()).toBeNull();
  expect(urls.size).toBe(0);
  expect(onStop).toHaveBeenCalledTimes(1);
  // Nothing left to reopen, and late results of the old session are ignored.
  const opened = deps.openCamera.mock.calls.length;
  rapid.next();
  expect(deps.openCamera).toHaveBeenCalledTimes(opened);
  await settle();
  expect(rapid.getSnapshot()).toBeNull();
});

it('does not run onStop when dismissed', () => {
  const { rapid, shoot, urls } = setup();
  const onStop = jest.fn();
  rapid.start({ gatheringId: 'g', onStop });
  shoot(photo());
  rapid.dismiss();
  expect(rapid.getSnapshot()).toBeNull();
  expect(urls.size).toBe(0);
  expect(onStop).not.toHaveBeenCalled();
});

it('counts refused photos', async () => {
  const { rapid, shoot } = setup({ refused: 1 });
  rapid.start({ gatheringId: 'g' });
  shoot(photo());
  await settle();
  expect(rapid.getSnapshot()).toMatchObject({ taken: 1, preparing: 0, refused: 1 });
});

it('turns away a video where videos are not taken, without reopening', () => {
  const { rapid, deps, shoot } = setup();
  rapid.start({ gatheringId: 'g' });
  shoot(clip());
  expect(deps.videoNotAllowed).toHaveBeenCalled();
  expect(deps.openCamera).toHaveBeenCalledTimes(1);
  expect(rapid.getSnapshot()).toBeNull();
});

it('sends a video from the camera the video way, with no sheet', async () => {
  const { rapid, deps, shoot } = setup();
  const onStop = jest.fn();
  rapid.start({ gatheringId: 'g', videos: { allowed: true } as VideoState, onStop });
  shoot(clip());
  await settle();
  expect(deps.addVideos).toHaveBeenCalledTimes(1);
  expect(deps.addPhotos).not.toHaveBeenCalled();
  expect(rapid.getSnapshot()).toBeNull();
  expect(onStop).toHaveBeenCalledTimes(1);
});

it('says how far the shots are', () => {
  const shots = { taken: 3, preparing: 0, refused: 0 };
  expect(rapidStatusText(shots, { kind: 'uploading', count: 2 })).toBe('3장 찍었어요 · 2장 올리는 중');
  expect(rapidStatusText({ ...shots, preparing: 1 }, { kind: 'idle' })).toBe('3장 찍었어요 · 1장 올리는 중');
  expect(rapidStatusText(shots, { kind: 'idle' })).toBe('3장 찍었어요 · 모두 올렸어요');
  expect(rapidStatusText(shots, { kind: 'offline', count: 3 })).toBe('3장 찍었어요 · 인터넷이 연결되면 3장을 올려요');
  expect(rapidStatusText(shots, { kind: 'failed', count: 1, message: '' })).toBe('3장 찍었어요 · 1장은 올리지 못했어요');
  expect(rapidStatusText({ ...shots, refused: 1 }, { kind: 'idle' })).toBe('3장 찍었어요 · 1장은 올리지 않았어요');
});
