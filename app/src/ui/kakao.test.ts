import { isKakaoInApp } from './kakao';

describe('isKakaoInApp', () => {
  it('recognises the KakaoTalk browser and nothing else', () => {
    expect(isKakaoInApp('Mozilla/5.0 (iPhone) AppleWebKit/605.1.15 Mobile/15E148 KAKAOTALK 11.0.0')).toBe(true);
    expect(isKakaoInApp('Mozilla/5.0 (Linux; Android 14) Chrome/130 Mobile Safari/537.36')).toBe(false);
  });
});
