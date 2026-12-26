import { fileName } from '../album/saveJob';
import { formatDate, formatDateTime, formatTime } from './format';

// 00:30 on 26 December in Korea; still the 25th in most other places.
const AT = '2026-12-25T15:30:00Z';

it('shows Korean dates and times wherever the phone is', () => {
  expect(formatDate(AT)).toBe('12월 26일');
  expect(formatDateTime(AT)).toMatch(/^12월 26일 오전 12:30$/);
  expect(formatTime(AT)).toBe('오전 12:30');
});

it('names a saved file after the Korean date', async () => {
  await expect(fileName({ id: 'abcdefgh', takenAt: AT }, 0, new Blob(['x']))).resolves.toContain('-20261226-');
});
