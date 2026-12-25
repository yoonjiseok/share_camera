import { coveredBy, daysText } from './coverage';

const members = [
  { userId: 'me', nickname: '나나' },
  { userId: 'u2', nickname: '지수' },
  { userId: 'u3', nickname: '민아' },
  { userId: 'u4', nickname: null },
];

describe('coveredBy', () => {
  it('says it is my subscription when I am one of the subscribers', () => {
    expect(coveredBy({ subscriberIds: ['u2', 'me'], coveredByMe: true }, members, 'me')).toBe('내 구독');
  });

  it('names the members whose subscription covers the room', () => {
    expect(coveredBy({ subscriberIds: ['u2'], coveredByMe: false }, members, 'me')).toBe('지수님의 구독');
    expect(coveredBy({ subscriberIds: ['u2', 'u3'], coveredByMe: false }, members, 'me')).toBe('지수님, 민아님의 구독');
  });

  it('falls back to a general wording when no subscriber has a name here', () => {
    expect(coveredBy({ subscriberIds: ['u4', 'gone'], coveredByMe: false }, members, 'me')).toBe('다른 멤버의 구독');
  });
});

describe('daysText', () => {
  it('uses the number the server sent, and nothing when it sent none', () => {
    expect(daysText(30)).toBe('30일');
    expect(daysText(14)).toBe('14일');
    expect(daysText(undefined)).toBeNull();
    expect(daysText(0)).toBeNull();
  });
});
