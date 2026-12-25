// Browser preview only: there is no share sheet, so show the link for copying.
export function shareLink(url: string): void {
  window.prompt('초대 링크를 복사해 주세요', url);
}

export async function copyLink(url: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(url);
    return true;
  } catch {
    window.prompt('초대 링크를 복사해 주세요', url);
    return false;
  }
}
