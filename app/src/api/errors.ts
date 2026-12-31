import type { ApiErrorCode } from './types';

export class ApiError extends Error {
  constructor(
    readonly status: number,
    // Server error code, or 'NETWORK' / 'UNKNOWN' for failures without one, or
    // 'OTHER_PARTICIPANT' when the session changed hands before the request could be sent.
    readonly code: ApiErrorCode | 'NETWORK' | 'UNKNOWN' | 'OTHER_PARTICIPANT',
    message?: string,
  ) {
    super(message ?? code);
    this.name = 'ApiError';
  }
}

const MESSAGES: Record<ApiError['code'], string> = {
  UNAUTHORIZED: '연결이 끊겼어요. 페이지를 새로고침해 주세요.',
  FORBIDDEN: '이 방의 멤버만 할 수 있어요.',
  KICKED_FROM_ROOM: '방 만든 사람이 내보낸 방에는 다시 들어올 수 없어요.',
  NOT_FOUND: '찾을 수 없어요. 이미 사라졌을 수 있어요.',
  VALIDATION: '입력한 내용을 다시 확인해 주세요.',
  ROOM_FULL: '방 인원이 가득 찼어요.',
  NICKNAME_TAKEN: '이 방에서 이미 쓰는 이름이에요. 다른 이름을 넣어 주세요.',
  INVITE_INVALID: '초대 링크가 만료됐거나 더 이상 쓸 수 없어요. 친구에게 새 링크를 부탁해 주세요.',
  GATHERING_ALREADY_OPEN: '이미 진행 중인 모임이 있어요.',
  AGE_NOT_CONFIRMED: '만 14세 이상 확인이 필요해요.',
  PHOTO_REMOVED: '방에서 뺀 사진이에요.',
  PHOTO_LOCKED: '잠긴 사진이에요. 방 종류를 바꾸면 볼 수 있어요.',
  GATHERING_CLOSED: '이미 끝난 모임이에요.',
  UPLOAD_INCOMPLETE: '사진이 아직 다 올라가지 않았어요. 잠시 뒤 다시 시도해 주세요.',
  KAKAO_REQUIRED: '카카오 로그인이 필요해요.',
  KAKAO_ALREADY_LINKED: '이미 다른 카카오 계정이 연결돼 있어요.',
  UPLOAD_NOT_OPEN_YET: '아직 올리기 기간이 아니에요.',
  UPLOAD_PERIOD_OVER: '올리기 기간이 끝났어요. 이제 보기와 내려받기만 할 수 있어요.',
  ROOM_PHOTO_CAP: '이 방에 올릴 수 있는 사진이 가득 찼어요.',
  UPLOADER_PHOTO_CAP: '한 사람이 올릴 수 있는 사진을 다 올렸어요.',
  VIDEO_NOT_ALLOWED: '동영상은 선결제 방에서만 올릴 수 있어요.',
  VIDEO_TOO_LONG: '동영상이 너무 길어요.',
  VIDEO_TOO_LARGE: '동영상 파일이 너무 커요.',
  VIDEO_TYPE_NOT_SUPPORTED: 'MP4나 MOV 동영상만 올릴 수 있어요.',
  VIDEO_UPLOADER_CAP: '한 사람이 올릴 수 있는 동영상을 다 올렸어요.',
  VIDEO_ROOM_CAP: '이 방의 동영상 용량이 가득 찼어요.',
  UPLOAD_RESTART_REQUIRED: '올리던 동영상이 사라졌어요. 처음부터 다시 올려 주세요.',
  PREPAID_GATHERING_FIXED: '행사 방은 모임을 따로 시작하거나 끝내지 않아요.',
  PLAN_CHANGE_NOT_ALLOWED: '지금은 방 종류를 바꿀 수 없어요.',
  ALREADY_SUBSCRIBED: '이미 구독 중인 방이에요.',
  PAYMENT_AMOUNT_MISMATCH: '결제 금액이 요금과 달라요.',
  REFUND_NOT_ALLOWED: '지금은 환불할 수 없는 결제예요.',
  EVENT_DATE_LOCKED: '사진이 올라온 뒤에는 행사 날짜를 바꿀 수 없어요.',
  ROOM_DELETED: '방 만든 사람이 지운 방이에요.',
  SUBSCRIPTION_ACTIVE: '결제 중인 방이 있어요. 구독을 먼저 해지해 주세요.',
  REFRESH_RETRY: '연결이 잠시 불안정해요. 조금 뒤에 다시 시도해 주세요.',
  TEMPORARILY_UNAVAILABLE: '잠시 후 다시 시도해 주세요.',
  FREE_ROOM_DAILY_LIMIT: '무료 방은 하루에 모임을 한 번만 시작할 수 있어요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 조금 뒤에 다시 시도해 주세요.',
  INTERNAL: '문제가 생겼어요. 잠시 뒤 다시 시도해 주세요.',
  NETWORK: '인터넷 연결을 확인하고 다시 시도해 주세요.',
  UNKNOWN: '문제가 생겼어요. 잠시 뒤 다시 시도해 주세요.',
  OTHER_PARTICIPANT: '다른 참여자로 바뀌었어요. 화면을 새로고침해 주세요.',
};

// The room's creator deleted it. Only those who were its members are told.
export function isRoomDeleted(error: unknown): boolean {
  return error instanceof ApiError && error.code === 'ROOM_DELETED';
}

// The room will not answer this participant again: they are no longer a member (kicked, or
// left), or it was deleted. It is not polled or asked again.
export function isRoomClosed(error: unknown): boolean {
  return (error instanceof ApiError && error.status === 403 && error.code === 'FORBIDDEN') || isRoomDeleted(error);
}

// For answers where the server's own sentence says more than the code: which rule was
// broken, how long to wait.
export function serverMessage(error: unknown): string {
  if (error instanceof ApiError && error.message !== error.code) return error.message;
  return errorMessage(error);
}

export function errorMessage(error: unknown): string {
  // The server's body limit: its code is VALIDATION, which would blame what was typed.
  if (error instanceof ApiError && error.status === 413) return '보내는 내용이 너무 커요.';
  if (error instanceof ApiError) return (MESSAGES as Record<string, string>)[error.code] ?? MESSAGES.UNKNOWN;
  return MESSAGES.UNKNOWN;
}
