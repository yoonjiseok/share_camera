import type { RoomDetail } from '../api/types';
import { albumBar, albumStatus, parseRoomTab, qrSize, roomAlbumId, roomQrPath } from './roomScreen';

const room = (value: object) => value as Pick<RoomDetail, 'prepaid' | 'openGathering'>;

it('reads the tab from the address', () => {
  expect(parseRoomTab(undefined)).toBe('photos');
  expect(parseRoomTab('photos')).toBe('photos');
  expect(parseRoomTab('something')).toBe('photos');
  expect(parseRoomTab('qr')).toBe('qr');
  expect(parseRoomTab(['qr', 'photos'])).toBe('qr');
  expect(roomQrPath('r')).toBe('/rooms/r?tab=qr');
});

it('shows the open gathering of a free or subscription room, or none', () => {
  expect(roomAlbumId(room({ prepaid: null, openGathering: { id: 'open' } }))).toBe('open');
  expect(roomAlbumId(room({ prepaid: null, openGathering: null }))).toBeNull();
});

it('shows the event gathering of a prepaid room, open or not', () => {
  const prepaid = { eventGatheringId: 'event' };
  expect(roomAlbumId(room({ prepaid, openGathering: { id: 'event' } }))).toBe('event');
  expect(roomAlbumId(room({ prepaid, openGathering: null }))).toBe('event');
});

const gathering = { selecting: false, phase: null, open: true, used: 3, importOpen: true };

it('keeps the camera bar on an open gathering', () => {
  expect(albumBar(gathering)).toBe('upload');
  expect(albumBar({ ...gathering, used: 0 })).toBe('upload');
});

it('has a bar in an event room only inside its upload window', () => {
  expect(albumBar({ ...gathering, phase: 'during' })).toBe('upload');
  expect(albumBar({ ...gathering, phase: 'before' })).toBe('none');
  expect(albumBar({ ...gathering, phase: 'after', open: false })).toBe('none');
});

it('offers what is left to do on a finished gathering', () => {
  const closed = { ...gathering, open: false };
  expect(albumBar(closed)).toBe('finished');
  expect(albumBar({ ...closed, importOpen: false })).toBe('finished');
  expect(albumBar({ ...closed, used: 0 })).toBe('finished');
  expect(albumBar({ ...closed, used: 0, importOpen: false })).toBe('none');
});

it('turns the bar over to the selection', () => {
  expect(albumBar({ ...gathering, selecting: true })).toBe('select');
  expect(albumBar({ ...gathering, phase: 'after', selecting: true })).toBe('select');
});

it('words the row above the photos', () => {
  const free = { open: true, event: false };
  expect(albumStatus({ state: 'unlimited', countLabel: '318장' }, free)).toEqual({
    live: true,
    text: '모임 중 · 사진 318장',
  });
  expect(albumStatus({ state: 'near', countLabel: '82 / 100장' }, free).text).toBe(
    '모임 중 · 사진 82 / 100장 · 한도 임박',
  );
  expect(albumStatus({ state: 'unlimited', countLabel: '5장' }, { open: true, event: true })).toEqual({
    live: false,
    text: '사진 5장',
  });
});

it('sizes the QR code to the phone', () => {
  expect(qrSize(390, 844, 20)).toBe(288);
  expect(qrSize(375, 667, 20)).toBe(288);
  expect(qrSize(320, 568, 20)).toBe(228);
  expect(qrSize(1440, 900, 20)).toBe(288);
  expect(qrSize(320, 400, 20)).toBe(160);
});
