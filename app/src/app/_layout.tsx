// Each weight is imported from its own folder: the package's index pulls in all nine font files.
import { NotoSansKR_400Regular } from '@expo-google-fonts/noto-sans-kr/400Regular';
import { NotoSansKR_500Medium } from '@expo-google-fonts/noto-sans-kr/500Medium';
import { QueryClient, QueryClientProvider, useQueryClient } from '@tanstack/react-query';
import { useFonts } from 'expo-font';
import { Stack } from 'expo-router';
import { StatusBar } from 'expo-status-bar';
import { useEffect, useState } from 'react';
import { View } from 'react-native';
import { SafeAreaProvider } from 'react-native-safe-area-context';

import { SaveSheet } from '../album/SaveSheet';
import { AuthProvider, useAuth } from '../auth/AuthContext';
import { ErrorState, Loading } from '../ui/components';
import { KakaoHint } from '../ui/KakaoHint';
import { colors, PAGE_WIDTH } from '../ui/theme';
import { onPhotoUploaded, startUploads } from '../upload';

// The browser tab's title on every screen (matches public/index.html).
const SITE_TITLE = 'sharecamera · 모임 사진 모으기';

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
          {/* One column: the whole width of a phone, centred on a desktop. */}
          <View style={{ flex: 1, width: '100%', maxWidth: PAGE_WIDTH, alignSelf: 'center' }}>
            <KakaoHint />
            <RootStack />
          </View>
          <SaveSheet />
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
        <Stack.Screen name="rooms/[roomId]/manage" />
        <Stack.Screen name="rooms/[roomId]/plan" options={{ presentation: 'modal' }} />
        <Stack.Screen name="new-room" options={{ presentation: 'modal' }} />
        <Stack.Screen name="gatherings/[gatheringId]/index" />
        <Stack.Screen name="gatherings/[gatheringId]/import" />
        <Stack.Screen name="settings" />
      </Stack.Protected>
      <Stack.Protected guard={signedIn && needsOnboarding}>
        <Stack.Screen name="onboarding" />
      </Stack.Protected>
    </Stack>
  );
}
