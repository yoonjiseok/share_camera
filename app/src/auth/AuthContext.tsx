import { useQueryClient } from '@tanstack/react-query';
import { createContext, type ReactNode, use, useCallback, useEffect, useMemo, useState } from 'react';

import { api, setSessionExpiredHandler } from '../api';
import { ApiError } from '../api/errors';
import type { AuthProvider as LoginProvider, UpdateMeRequest, User } from '../api/types';
import { signOutOfBilling } from '../billing/purchases';
import { clearPendingInvite } from '../invite/pendingInvite';
import { unregisterPush } from '../push/push';
import { uploadQueue } from '../upload';
import { type ProviderCredentials, signOutOfProviders } from './providers';
import { tokenStore } from './tokenStore';

type AuthState =
  | { status: 'loading' }
  // Tokens exist but the profile could not be loaded (e.g. offline at launch).
  | { status: 'error' }
  | { status: 'signedOut' }
  | { status: 'signedIn'; user: User };

type AuthContextValue = {
  state: AuthState;
  // True when signed in but nickname / color / age confirmation is still missing.
  needsOnboarding: boolean;
  retry: () => void;
  signIn: (provider: LoginProvider, credentials: ProviderCredentials) => Promise<void>;
  updateProfile: (changes: UpdateMeRequest) => Promise<void>;
  signOut: () => Promise<void>;
  deleteAccount: () => Promise<void>;
};

const AuthContext = createContext<AuthContextValue | null>(null);

export function isProfileComplete(user: User): boolean {
  return Boolean(user.nickname && user.profileColor && user.ageConfirmed);
}

// Restores the session from stored tokens at launch.
async function loadSession(): Promise<AuthState> {
  try {
    if (!(await tokenStore.get())) return { status: 'signedOut' };
    return { status: 'signedIn', user: await api.getMe() };
  } catch (error) {
    const expired = error instanceof ApiError && error.status === 401;
    return { status: expired ? 'signedOut' : 'error' };
  }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [state, setState] = useState<AuthState>({ status: 'loading' });

  const reset = useCallback(async () => {
    // While the access token still works: stop notifications to this device.
    await unregisterPush();
    // Photos still waiting must not go up under the next login.
    await uploadQueue.clear();
    await signOutOfBilling();
    await tokenStore.clear();
    await clearPendingInvite();
    await signOutOfProviders();
    queryClient.clear();
    setState({ status: 'signedOut' });
  }, [queryClient]);

  useEffect(() => {
    setSessionExpiredHandler(() => {
      queryClient.clear();
      setState({ status: 'signedOut' });
    });
    void loadSession().then(setState);
    return () => setSessionExpiredHandler(() => {});
  }, [queryClient]);

  const value = useMemo<AuthContextValue>(
    () => ({
      state,
      needsOnboarding: state.status === 'signedIn' && !isProfileComplete(state.user),
      retry: () => {
        setState({ status: 'loading' });
        void loadSession().then(setState);
      },
      signIn: async (provider, credentials) => {
        const result = await api.login({ provider, ...credentials });
        await tokenStore.set(result);
        setState({ status: 'signedIn', user: result.user });
      },
      updateProfile: async (changes) => {
        const user = await api.updateMe(changes);
        setState({ status: 'signedIn', user });
      },
      signOut: reset,
      deleteAccount: async () => {
        await unregisterPush();
        await api.deleteMe();
        await reset();
      },
    }),
    [state, reset],
  );

  return <AuthContext value={value}>{children}</AuthContext>;
}

export function useAuth(): AuthContextValue {
  const value = use(AuthContext);
  if (!value) throw new Error('useAuth must be used inside AuthProvider');
  return value;
}
