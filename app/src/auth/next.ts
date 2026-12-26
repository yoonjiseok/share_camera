import type { KakaoNext } from './kakao';

// What to open once the person is back from Kakao (and has a profile). Memory only.
let next: KakaoNext = 'home';

export const setNext = (value: KakaoNext) => {
  next = value;
};

export const peekNext = () => next;

export const clearNext = () => setNext('home');
