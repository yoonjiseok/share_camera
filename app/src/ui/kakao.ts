// The browser inside KakaoTalk, where downloads and sharing files are often missing.
export function isKakaoInApp(userAgent: string): boolean {
  return /KAKAOTALK/i.test(userAgent);
}

export const inKakaoTalk = () => typeof navigator !== 'undefined' && isKakaoInApp(navigator.userAgent);

// True when something the site needs is missing here. Sharing files is what saving several
// photos relies on; IndexedDB and createImageBitmap are what uploading relies on.
export function missingCapability(): boolean {
  return !navigator.canShare || !window.indexedDB || !window.createImageBitmap;
}
