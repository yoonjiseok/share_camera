import { canSignOutOthers, otherSessionCount, otherSessionsCaption } from './otherSessions';

describe('otherSessionCount', () => {
  it('passes a count on, zero included', async () => {
    await expect(otherSessionCount(async () => 0)).resolves.toBe(0);
    await expect(otherSessionCount(async () => 3)).resolves.toBe(3);
  });

  it('is unknown when the answer has no usable number', async () => {
    for (const answer of [undefined, null, '2', -1, 1.5, NaN]) {
      await expect(otherSessionCount(async () => answer)).resolves.toBeNull();
    }
  });

  it('is unknown when the request fails', async () => {
    await expect(
      otherSessionCount(async () => {
        throw new Error('404');
      }),
    ).resolves.toBeNull();
  });
});

describe('the settings row', () => {
  it('says how many other devices are signed in', () => {
    expect(otherSessionsCaption(2)).toBe('다른 기기 2곳에서 로그인되어 있어요');
    expect(otherSessionsCaption(0)).toBe('이 기기에서만 로그인되어 있어요');
    expect(otherSessionsCaption(null)).toBeNull();
  });

  it('is disabled only when there is known to be no other device', () => {
    expect(canSignOutOthers(0)).toBe(false);
    expect(canSignOutOthers(1)).toBe(true);
    expect(canSignOutOthers(null)).toBe(true);
  });
});
