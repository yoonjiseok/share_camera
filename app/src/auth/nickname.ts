import { ApiError } from '../api/errors';

// As the server stores it: trimmed, each run of spaces one space.
export function cleanNickname(value: string): string {
  return value.replace(/\s+/g, ' ').trim();
}

// Another current member of one of the rooms already has the nickname.
export function isNicknameTaken(error: unknown): boolean {
  return error instanceof ApiError && error.code === 'NICKNAME_TAKEN';
}
