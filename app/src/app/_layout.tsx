// Each weight is imported from its own folder: the package's index pulls in all nine font files.
import { NotoSansKR_400Regular } from '@expo-google-fonts/noto-sans-kr/400Regular';
import { NotoSansKR_500Medium } from '@expo-google-fonts/noto-sans-kr/500Medium';
import { MutationCache, QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { FontDisplay, useFonts } from 'expo-font';
import { type ErrorBoundaryProps, Stack, usePathname } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { View } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { SaveSheet } from '../album/SaveSheet';
import { isRoomClosed } from '../api/errors';
import { AuthProvider, useAuth } from '../auth/AuthContext';
import { isQrDisplayPath } from '../room/qrDisplay';
import { Button, Centered, EmptyState, ErrorState, Loading } from '../ui/components';
import { ConfirmHost } from '../ui/ConfirmHost';
import { KakaoHint } from '../ui/KakaoHint';
import { colors, PAGE_WIDTH, spacing } from '../ui/theme';
import { onPhotoUploaded, startUploads } from '../upload';
import { RapidSheet } from '../upload/RapidSheet';
import { rapidShoot } from '../upload/rapidShoot';
import { StrandedPhotos } from '../upload/StrandedPhotos';

// A screen that failed to draw: say so and offer the way home (a full reload).
export function ErrorBoundary({ retry }: ErrorBoundaryProps) {
  return (
    <Centered>
      <EmptyState title="화면을 보여주지 못했어요" message="잠시 뒤 다시 시도해 주세요.">
        <View style={{ gap: spacing.sm, marginTop: spacing.xl, alignSelf: 'stretch' }}>
          <Button title="다시 시도" size="md" onPress={() => void retry()} />
          <Button title="처음으로" variant="outline" size="md" onPress={() => window.location.assign('/')} />
        </View>
      </EmptyState>
    </Centered>
  );
}

// The browser tab's title on every screen (matches public/index.html).
const SITE_TITLE = 'sharecamera · 모임 사진 모으기';

function createQueryClient(): QueryClient {
  const client: QueryClient = new QueryClient({
    defaultOptions: { queries: { retry: (count, error) => count < 1 && !isRoomClosed(error) } },
    // Refused as no member: reload, so that the screen on top finds out and says so.
    mutationCache: new MutationCache({
      onError: (error) => {
        if (isRoomClosed(error)) void client.invalidateQueries();
      },
    }),
  });
  return client;
}

export default function RootLayout() {
  const [queryClient] = useState(createQueryClient);
  // The QR display takes the whole window, with nothing around it.
  const fullWindow = isQrDisplayPath(usePathname());
  // Not waited for: the system font stands in until these arrive (theme.ts).
  useFonts({
    NotoSansKR_400Regular: { uri: NotoSansKR_400Regular, display: FontDisplay.SWAP },
    NotoSansKR_500Medium: { uri: NotoSansKR_500Medium, display: FontDisplay.SWAP },
  });

  return (
    <SafeAreaProvider>
      <QueryClientProvider client={queryClient}>
        <AuthProvider>
          <StatusBar style="dark" />
          {/* One column: the whole width of a phone, centred on a desktop. */}
          <View style={{ flex: 1, width: '100%', maxWidth: fullWindow ? undefined : PAGE_WIDTH, alignSelf: 'center' }}>
            {!fullWindow && <KakaoHint />}
            <RootStack />
          </View>
          <SaveSheet />
          <RapidSheet />
          <StrandedPhotos />
          <ConfirmHost />
        </AuthProvider>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}

function RootStack() {
  const { state, needsOnboarding, retry } = useAuth();
  const queryClient = useQueryClient();
  const signedIn = state.status === 'signedIn';
  const ready = signedIn && !needsOnboarding;
  const userId = state.status === 'signedIn' ? state.user.id : null;

  // Uploads: resume what is left in the saved queue, and reload a gathering's photos when
  // one of ours arrives.
  useEffect(() => {
    if (!ready || !userId) return;
    const stopSending = startUploads(userId);
    const stopListening = onPhotoUploaded((gatheringId) => {
      void queryClient.invalidateQueries({ queryKey: ['gathering', gatheringId] });
      void queryClient.invalidateQueries({ queryKey: ['photos', gatheringId] });
      // An event room counts its photos.
      void queryClient.invalidateQueries({ queryKey: ['room'] });
    });
    return () => {
      stopSending();
      stopListening();
      rapidShoot.dismiss();
    };
  }, [ready, userId, queryClient]);

  if (state.status === 'loading') return <Loading />;
  if (state.status === 'error') {
    return <ErrorState message="인터넷 연결을 확인하고 다시 시도해 주세요." onRetry={retry} />;
  }

  return (
    <Stack screenOptions={{ title: SITE_TITLE, headerShown: false, contentStyle: { backgroundColor: colors.surface } }}>
      {/* Open to anyone. The first is where a closed screen falls back to. */}
      <Stack.Screen name="index" />
      <Stack.Screen name="scan" />
      <Stack.Screen name="i/[code]" />
      <Stack.Screen name="auth/kakao" />
      <Stack.Protected guard={ready}>
        <Stack.Screen name="rooms/[roomId]/index" />
        <Stack.Screen name="rooms/[roomId]/invite" />
        <Stack.Screen name="rooms/[roomId]/qr" />
        <Stack.Screen name="rooms/[roomId]/members" />
        <Stack.Screen name="rooms/[roomId]/manage" />
        <Stack.Screen name="rooms/[roomId]/delete" />
        <Stack.Screen name="rooms/[roomId]/plan" options={{ presentation: 'modal' }} />
        <Stack.Screen name="new-room" options={{ presentation: 'modal' }} />
        <Stack.Screen name="gatherings/[gatheringId]/index" />
        <Stack.Screen name="gatherings/[gatheringId]/import" />
        <Stack.Screen name="settings" />
        <Stack.Screen name="payments" />
      </Stack.Protected>
      <Stack.Protected guard={signedIn && needsOnboarding}>
        <Stack.Screen name="onboarding" />
      </Stack.Protected>
    </Stack>
  );
}
