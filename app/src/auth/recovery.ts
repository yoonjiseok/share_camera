import { ApiError, serverMessage } from '../api/errors';

// Why a try to come back with the password failed. `blocked`: the day's limit of wrong
// passwords is reached, so no further try is offered for this member.
export function recoveryFailure(error: unknown): { message: string; blocked: boolean } {
  return {
    message: serverMessage(error),
    blocked: error instanceof ApiError && error.code === 'RECOVERY_BLOCKED',
  };
}
