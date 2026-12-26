import { Alert } from './alert';

// Sharing a room link goes through the phone's share sheet (KakaoTalk is one of the
// choices). No Kakao SDK. Without a share sheet the link is copied.

export async function copyLink(url: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(url);
    return true;
  } catch {
    window.prompt('초대 링크를 복사해 주세요', url);
    return false;
  }
}

export async function shareLink(url: string, roomName?: string): Promise<void> {
  if (navigator.share) {
    try {
      await navigator.share({
        title: roomName ?? '모임방 초대',
        text: roomName ? `'${roomName}' 모임방에 사진을 모아요` : undefined,
        url,
      });
      return;
    } catch (error) {
      // Closed by the user.
      if ((error as { name?: string }).name === 'AbortError') return;
    }
  }
  if (await copyLink(url)) Alert.alert('링크를 복사했어요', '카카오톡 대화창에 붙여 넣어 주세요.');
}
