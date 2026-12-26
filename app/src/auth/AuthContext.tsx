import { useQueryClient } from '@tanstack/react-query';
import { createContext, type ReactNode, use, useCallback, useEffect, useMemo, useRef, useState } from 'react';

import { api, setSessionHandlers } from '../api';
import type { JoinRequest, KakaoRequest, Room, UpdateMeRequest, User } from '../api/types';
import { signOutOfBilling } from '../billing/purchases';
import { uploadQueue } from '../upload';

type AuthState =
  | { status: 'loading' }
  // The session could not be checked (e.g. offline when the page was opened).
  | { status: 'error' }
  | { status: 'signedOut' }
  | { status: 'signedIn'; user: User };

type AuthContextValue = {
  state: AuthState;
  // True when there is a session but nickname / color / age confirmation is still missing
  // (a participant that Kakao login just created).
  needsOnboarding: boolean;
  retry: () => void;
  // Join a room without a login.
  join: (code: string, body: JoinRequest) => Promise<Room>;
  // Come back as a participant who set a password; resolves with the invite's room.
  recover: (code: string, userId: string, pin: string) => Promise<Room>;
  setPin: (pin: string) => Promise<void>;
  removePin: () => Promise<void>;
  // Links Kakao to the current participant, or logs in when there is no session.
  // `merged`: this participant was joined with the one that already had the Kakao account.
  continueWithKakao: (body: KakaoRequest) => Promise<{ merged: boolean }>;
  updateProfile: (changes: UpdateMeRequest) => Promise<void>;
  signOut: () => Promise<void>;
  deleteAccount: () => Promise<void>;
};

const AuthContext = createContext<AuthContextValue | null>(null);

export function isProfileComplete(user: User): boolean {
  return Boolean(user.nickname && user.profileColor && user.ageConfirmed);
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [state, setState] = useState<AuthState>({ status: 'loading' });
  const userId = useRef<string | null>(null);

  const adopt = useCallback(
    (user: User) => {
      // Another participant (another tab logged in, or a merge): nothing cached is theirs.
      if (userId.current !== null && userId.current !== user.id) queryClient.clear();
      userId.current = user.id;
      setState({ status: 'signedIn', user });
    },
    [queryClient],
  );

  const forget = useCallback(() => {
    userId.current = null;
    queryClient.clear();
    setState({ status: 'signedOut' });
  }, [queryClient]);

  // Restores the session from the cookie when the page is opened.
  const load = useCallback(
    () =>
      api.restoreSession().then(
        (session) => {
          if (session) adopt(session.user);
          else if (userId.current === null) setState({ status: 'signedOut' });
        },
        () => setState({ status: 'error' }),
      ),
    [adopt],
  );

  useEffect(() => {
    setSessionHandlers({ onSession: (session) => adopt(session.user), onSessionEnded: forget });
    void load();
    return () => setSessionHandlers(null);
  }, [adopt, forget, load]);

  const value = useMemo<AuthContextValue>(() => {
    const reset = async () => {
      // Photos still waiting must not go up under the next login.
      await uploadQueue.clear();
      await signOutOfBilling();
      forget();
    };
    return {
      state,
      needsOnboarding: state.status === 'signedIn' && !isProfileComplete(state.user),
      retry: () => {
        setState({ status: 'loading' });
        void load();
      },
      join: async (code, body) => {
        const result = await api.joinAsGuest(code, body);
        adopt(result.user);
        return result.room;
      },
      recover: async (code, userId, pin) => {
        const result = await api.recover(code, userId, pin);
        adopt(result.user);
        return result.room;
      },
      setPin: async (pin) => {
        await api.setPin(pin);
        adopt(await api.getMe());
      },
      removePin: async () => {
        await api.removePin();
        adopt(await api.getMe());
      },
      continueWithKakao: async (body) => {
        if (state.status !== 'signedIn') {
          adopt((await api.loginWithKakao(body)).user);
          return { merged: false };
        }
        const result = await api.linkKakao(body);
        if (result.merged) await uploadQueue.reassign(state.user.id, result.user.id);
        adopt(result.user);
        return { merged: result.merged };
      },
      updateProfile: async (changes) => adopt(await api.updateMe(changes)),
      // Fails (and keeps the session) when the server cannot be told: the cookie would
      // otherwise sign the person back in on the next visit.
      signOut: async () => {
        await api.logout();
        await reset();
      },
      deleteAccount: async () => {
        await api.deleteMe();
        await reset();
      },
    };
  }, [state, adopt, forget, load]);

  return <AuthContext value={value}>{children}</AuthContext>;
}

export function useAuth(): AuthContextValue {
  const value = use(AuthContext);
  if (!value) throw new Error('useAuth must be used inside AuthProvider');
  return value;
}
