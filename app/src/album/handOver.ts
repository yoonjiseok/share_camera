import { downloadZip } from 'client-zip';

import { Alert } from '../ui/alert';
import { inKakaoTalk } from '../ui/kakao';
import { BATCH_LIMITS, type SaveFile } from './saveJob';

// Putting files on the phone: the share sheet on touch devices, otherwise a download.

export const KAKAO_SAVE_TITLE = '카카오톡 안에서는 저장이 안 될 수 있어요';
export const KAKAO_SAVE_HINT = "메뉴에서 '다른 브라우저로 열기'를 눌러 주세요.";

export const toFiles = (files: SaveFile[]) =>
  files.map((file) => new File([file.blob], file.name, { type: file.blob.type }));

// Desktop browsers can share too, but there a download is what people expect.
export const canShare = (files: SaveFile[]) =>
  window.matchMedia('(pointer: coarse)').matches && (navigator.canShare?.({ files: toFiles(files) }) ?? false);

export function download(blob: Blob, name: string, keepMs = 60_000): void {
  const href = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = href;
  link.download = name;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(href), keepMs);
}

// Call from a tap with the files already in memory: the share sheet opens only from a tap.
export async function handOver(files: SaveFile[]): Promise<void> {
  if (files.length === 0) return Alert.alert('저장할 파일을 찾지 못했어요');
  const bytes = files.reduce((sum, file) => sum + file.blob.size, 0);
  if (files.length <= BATCH_LIMITS.share.count && bytes <= BATCH_LIMITS.share.bytes && canShare(files)) {
    try {
      // What the person does in the share sheet is not known: nothing is claimed.
      return await navigator.share({ files: toFiles(files) });
    } catch (error) {
      if ((error as { name?: string }).name === 'AbortError') return;
    }
  }
  if (files.length === 1) download(files[0].blob, files[0].name);
  else {
    const zip = await downloadZip(files.map((file) => ({ name: file.name, input: file.blob }))).blob();
    download(zip, 'sharecamera.zip');
  }
  // KakaoTalk's browser can ignore downloads without saying so.
  if (inKakaoTalk()) Alert.alert(KAKAO_SAVE_TITLE, KAKAO_SAVE_HINT);
  else Alert.alert("'내려받기' 폴더에 저장했어요");
}
