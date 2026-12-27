import { formatBytes, formatDuration } from '../../ui/format';
import { checkVideos, isVideoFile } from './caps';

const GIB = 2 ** 30;
const limits = {
  allowed: true,
  maxDurationSeconds: 300,
  maxBytes: GIB,
  perUploader: 10,
  uploaderCount: 0,
  roomBytesLimit: 20 * GIB,
  roomBytesUsed: 0,
};
const video = (size = 100, durationMs = 1000) => ({ size, durationMs });

describe('checkVideos', () => {
  it('lets through what is within every limit', () => {
    expect(checkVideos([video(GIB, 300_000)], limits)).toEqual([null]);
  });

  it('says why each cannot go', () => {
    expect(checkVideos([video(1, 301_000)], limits)).toEqual(['5분이 넘는 동영상은 올릴 수 없어요']);
    expect(checkVideos([video(GIB + 1)], limits)).toEqual(['1GB가 넘는 동영상은 올릴 수 없어요']);
    expect(checkVideos([video()], { ...limits, allowed: false })).toEqual(['동영상은 선결제 방에서만 올릴 수 있어요']);
  });

  it('counts the ones before against the ones after', () => {
    expect(checkVideos([video(), video()], { ...limits, uploaderCount: 9 })).toEqual([
      null,
      '동영상은 한 사람이 10개까지 올릴 수 있어요',
    ]);
    expect(checkVideos([video(GIB), video(GIB), video(1)], { ...limits, roomBytesUsed: 19 * GIB })).toEqual([
      null,
      '이 방의 동영상 용량이 가득 찼어요',
      '이 방의 동영상 용량이 가득 찼어요',
    ]);
  });

  it('counts what waits here, and lets an unfinished upload back in', () => {
    const full = { ...limits, uploaderCount: 10 };
    expect(checkVideos([video(50)], limits, { count: 10, bytes: 0, unfinishedSizes: [] })[0]).not.toBeNull();
    expect(checkVideos([video(50), video(50)], full, { count: 0, bytes: 0, unfinishedSizes: [50] })).toEqual([
      null,
      '동영상은 한 사람이 10개까지 올릴 수 있어요',
    ]);
  });
});

describe('video wording', () => {
  it('knows a video by its type or name', () => {
    expect(isVideoFile({ type: 'video/mp4', name: 'a' })).toBe(true);
    expect(isVideoFile({ type: '', name: 'IMG.MOV' })).toBe(true);
    expect(isVideoFile({ type: 'image/heic', name: 'a.heic' })).toBe(false);
  });

  it('writes lengths and sizes', () => {
    expect([formatDuration(400), formatDuration(65_999), formatDuration(300_000)]).toEqual(['0:01', '1:05', '5:00']);
    expect([formatBytes(12.4 * GIB), formatBytes(50 * GIB), formatBytes(850 * 2 ** 20)]).toEqual([
      '12.4GB',
      '50GB',
      '850MB',
    ]);
  });
});
