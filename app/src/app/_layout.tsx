// Each weight is imported from its own folder: the package's index pulls in all nine font files.
import { NotoSansKR_400Regular } from '@expo-google-fonts/noto-sans-kr/400Regular';
import { NotoSansKR_500Medium } from '@expo-google-fonts/noto-sans-kr/500Medium';
import { QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { useFonts } from 'expo-font';
import { Stack, useRouter } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { AppState } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { AuthProvider, useAuth } from '../auth/AuthContext';
import { captureInstallInvite } from '../invite/installReferrer';
import { takePendingInvite } from '../invite/pendingInvite';
import { registerPush, subscribePush } from '../push/push';
import { pushRoute } from '../push/target';
import { ErrorState, Loading } from '../ui/components';
import { colors } from '../ui/theme';
import { onPhotoUploaded, uploadQueue } from '../upload';

export default function RootLayout() {
  const [queryClient] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: 1 } } }));
  const [fontsLoaded, fontError] = useFonts({
    NotoSansKR_400Regular,
    NotoSansKR_500Medium,
  });

  // If the font cannot load, carry on with the system font rather than block the app.
  if (!fontsLoaded && !fontError) return null;

  return (
    <SafeAreaProvider>
      <QueryClientProvider client={queryClient}>
        <AuthProvider>
          <StatusBar style="dark" />
          <RootStack />
        </AuthProvider>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}

function RootStack() {
  const { state, needsOnboarding, retry } = useAuth();
  const router = useRouter();
  const queryClient = useQueryClient();
  const signedIn = state.status === 'signedIn';
  const ready = signedIn && !needsOnboarding;

  // Continue an invite that was opened before login / onboarding finished, or (Android)
  // the one the app was installed from.
  useEffect(() => {
    if (!ready) return;
    let cancelled = false;
    void captureInstallInvite()
      .then(takePendingInvite)
      .then((code) => {
        if (code && !cancelled) router.push(`/i/${code}`);
      });
    return () => {
      cancelled = true;
    };
  }, [ready, router]);

  // Uploads: resume the saved queue at launch and whenever the app comes to the front,
  // and reload a gathering's photos when one of ours arrives.
  useEffect(() => {
    if (!ready) return;
    void uploadQueue.drain();
    const appState = AppState.addEventListener('change', (next) => {
      if (next === 'active') void uploadQueue.drain();
    });
    const stopUploads = onPhotoUploaded((gatheringId) => {
      void queryClient.invalidateQueries({ queryKey: ['gathering', gatheringId] });
      void queryClient.invalidateQueries({ queryKey: ['photos', gatheringId] });
    });
    return () => {
      appState.remove();
      stopUploads();
    };
  }, [ready, queryClient]);

  // Notifications: register this device, reload on arrival, open the room or gathering on tap.
  useEffect(() => {
    if (!ready) return;
    void registerPush();
    return subscribePush({
      onForeground: () => void queryClient.invalidateQueries(),
      onOpen: (target) => {
        void queryClient.invalidateQueries();
        const route = pushRoute(target);
        if (route) router.push(route);
      },
    });
  }, [ready, queryClient, router]);

  if (state.status === 'loading') return <Loading />;
  if (state.status === 'error') {
    return <ErrorState message="인터넷 연결을 확인하고 다시 시도해 주세요." onRetry={retry} />;
  }

  return (
    <Stack screenOptions={{ headerShown: false, contentStyle: { backgroundColor: colors.surface } }}>
      <Stack.Protected guard={ready}>
        <Stack.Screen name="index" />
        <Stack.Screen name="scan" />
        <Stack.Screen name="rooms/[roomId]/index" />
        <Stack.Screen name="rooms/[roomId]/invite" />
        <Stack.Screen name="rooms/[roomId]/manage" />
        <Stack.Screen name="paywall" options={{ presentation: 'modal' }} />
        <Stack.Screen name="gatherings/[gatheringId]/index" />
        <Stack.Screen name="gatherings/[gatheringId]/camera" options={{ animation: 'fade' }} />
        <Stack.Screen name="gatherings/[gatheringId]/import" />
        <Stack.Screen name="settings" />
      </Stack.Protected>
      <Stack.Protected guard={signedIn && needsOnboarding}>
        <Stack.Screen name="onboarding" />
      </Stack.Protected>
      <Stack.Protected guard={!signedIn}>
        <Stack.Screen name="login" />
      </Stack.Protected>
      <Stack.Screen name="i/[code]" />
    </Stack>
  );
}
