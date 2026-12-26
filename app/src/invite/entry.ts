// What the invite screen shows: the steps of entering without a login, and why entering
// was refused.
import { ApiError, errorMessage, serverMessage } from '../api/errors';
import { isNicknameTaken } from '../auth/nickname';
import { SessionNicknameTaken } from './enter';

// Without a session: choose Kakao or not, then (without) a warning once, then the form.
export type GuestStep = 'choose' | 'notice' | 'form';

export function nextGuestStep(step: GuestStep): GuestStep {
  return step === 'choose' ? 'notice' : 'form';
}

export type Refusal =
  // Another member has the session participant's nickname: ask for another.
  | { type: 'sameName'; message: string | null }
  // The nickname typed on the form is taken.
  | { type: 'nickname'; message: string }
  | { type: 'gone' }
  | { type: 'kicked' }
  | { type: 'ageNeeded'; message: string }
  | { type: 'notice'; message: string };

export const isGone = (error: unknown) =>
  error instanceof ApiError && (error.code === 'NOT_FOUND' || error.code === 'INVITE_INVALID');

// `accepting`: the refusal is about entering the room with a session, not about joining as a
// new participant or saving the profile.
export function refusal(error: unknown, accepting: boolean): Refusal {
  if (error instanceof SessionNicknameTaken) return { type: 'sameName', message: null };
  if (isNicknameTaken(error)) {
    return { type: accepting ? 'sameName' : 'nickname', message: errorMessage(error) };
  }
  if (isGone(error)) return { type: 'gone' };
  if (error instanceof ApiError) {
    if (error.code === 'KICKED_FROM_ROOM') return { type: 'kicked' };
    if (error.code === 'AGE_NOT_CONFIRMED') return { type: 'ageNeeded', message: errorMessage(error) };
    if (error.code === 'ROOM_FULL') {
      return { type: 'notice', message: '방 인원이 가득 찼어요. 방을 만든 사람에게 알려 주세요.' };
    }
    // What was wrong, or what to wait for, is in the server's sentence.
    if (error.code === 'VALIDATION' || error.code === 'RATE_LIMITED') {
      return { type: 'notice', message: serverMessage(error) };
    }
  }
  return { type: 'notice', message: errorMessage(error) };
}
