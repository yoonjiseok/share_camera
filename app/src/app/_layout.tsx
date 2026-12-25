import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { Stack, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';

import { AuthProvider, useAuth } from '../auth/AuthContext';
import { takePendingInvite } from '../invite/pendingInvite';
import { ErrorState, Loading } from '../ui/components';
import { colors } from '../ui/theme';

export default function RootLayout() {
  const [queryClient] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: 1 } } }));
  return (
    <QueryClientProvider client={queryClient}>
      <AuthProvider>
        <StatusBar style="dark" />
        <RootStack />
      </AuthProvider>
    </QueryClientProvider>
  );
}

function RootStack() {
  const { state, needsOnboarding, retry } = useAuth();
  const router = useRouter();
  const signedIn = state.status === 'signedIn';
  const ready = signedIn && !needsOnboarding;

  // Continue an invite that was opened before login / onboarding finished.
  useEffect(() => {
    if (!ready) return;
    let cancelled = false;
    void takePendingInvite().then((code) => {
      if (code && !cancelled) router.push(`/i/${code}`);
    });
    return () => {
      cancelled = true;
    };
  }, [ready, router]);

  if (state.status === 'loading') return <Loading />;
  if (state.status === 'error') {
    return <ErrorState message="인터넷 연결을 확인하고 다시 시도해 주세요." onRetry={retry} />;
  }

  return (
    <Stack
      screenOptions={{
        headerStyle: { backgroundColor: colors.background },
        headerShadowVisible: false,
        headerTintColor: colors.text,
        headerBackButtonDisplayMode: 'minimal',
        contentStyle: { backgroundColor: colors.background },
      }}>
      <Stack.Protected guard={ready}>
        <Stack.Screen name="index" options={{ title: '내 방' }} />
        <Stack.Screen name="rooms/[roomId]" options={{ title: '' }} />
        <Stack.Screen name="settings" options={{ title: '설정' }} />
      </Stack.Protected>
      <Stack.Protected guard={signedIn && needsOnboarding}>
        <Stack.Screen name="onboarding" options={{ title: '프로필 만들기' }} />
      </Stack.Protected>
      <Stack.Protected guard={!signedIn}>
        <Stack.Screen name="login" options={{ headerShown: false }} />
      </Stack.Protected>
      <Stack.Screen name="i/[code]" options={{ title: '초대' }} />
    </Stack>
  );
}
