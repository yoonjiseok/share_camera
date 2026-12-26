import type { ApiErrorCode } from './types';

export class ApiError extends Error {
  constructor(
    readonly status: number,
    // Server error code, or 'NETWORK' / 'UNKNOWN' for failures without one.
    readonly code: ApiErrorCode | 'NETWORK' | 'UNKNOWN',
    message?: string,
  ) {
    super(message ?? code);
    this.name = 'ApiError';
  }
}

const MESSAGES: Record<ApiError['code'], string> = {
  UNAUTHORIZED: '연결이 끊겼어요. 페이지를 새로고침해 주세요.',
  FORBIDDEN: '이 방의 멤버만 할 수 있어요.',
  NOT_FOUND: '찾을 수 없어요. 이미 사라졌을 수 있어요.',
  VALIDATION: '입력한 내용을 다시 확인해 주세요.',
  ROOM_FULL: '방 인원이 가득 찼어요.',
  INVITE_INVALID: '초대 링크가 만료됐거나 더 이상 쓸 수 없어요. 친구에게 새 링크를 부탁해 주세요.',
  GATHERING_ALREADY_OPEN: '이미 진행 중인 모임이 있어요.',
  AGE_NOT_CONFIRMED: '만 14세 이상 확인이 필요해요.',
  PHOTO_LOCKED: '잠긴 사진이에요. 방을 구독하면 볼 수 있어요.',
  GATHERING_CLOSED: '이미 끝난 모임이에요.',
  UPLOAD_INCOMPLETE: '사진이 아직 다 올라가지 않았어요. 잠시 뒤 다시 시도해 주세요.',
  KAKAO_REQUIRED: '카카오 로그인이 필요해요.',
  KAKAO_ALREADY_LINKED: '이미 다른 카카오 계정이 연결돼 있어요.',
  RATE_LIMITED: '요청이 잠시 몰렸어요. 조금 뒤에 다시 시도해 주세요.',
  INTERNAL: '문제가 생겼어요. 잠시 뒤 다시 시도해 주세요.',
  NETWORK: '인터넷 연결을 확인하고 다시 시도해 주세요.',
  UNKNOWN: '문제가 생겼어요. 잠시 뒤 다시 시도해 주세요.',
};

// For answers where the server's own sentence says more than the code: which password rule,
// how long a lock lasts.
export function serverMessage(error: unknown): string {
  if (error instanceof ApiError && error.message !== error.code) return error.message;
  return errorMessage(error);
}

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return MESSAGES[error.code] ?? MESSAGES.UNKNOWN;
  return MESSAGES.UNKNOWN;
}
