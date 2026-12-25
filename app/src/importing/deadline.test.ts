import { importAvailability } from './deadline';

const now = new Date('2026-12-25T12:00:00Z');

describe('importAvailability', () => {
  it('is not offered while the gathering is open', () => {
    expect(importAvailability({ status: 'open', importDeadline: null }, now)).toBe('notYet');
  });

  it('is offered after the gathering ended, until the deadline', () => {
    expect(importAvailability({ status: 'closed', importDeadline: '2026-12-25T12:00:01Z' }, now)).toBe('open');
  });

  it('ends at the deadline', () => {
    expect(importAvailability({ status: 'closed', importDeadline: '2026-12-25T12:00:00Z' }, now)).toBe('ended');
    expect(importAvailability({ status: 'closed', importDeadline: '2026-12-20T00:00:00Z' }, now)).toBe('ended');
  });

  it('does not invent a deadline when the server sends none', () => {
    expect(importAvailability({ status: 'closed', importDeadline: null }, now)).toBe('open');
  });
});
