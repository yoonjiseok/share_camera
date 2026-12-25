import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { Text, View } from 'react-native';

import { api } from '../../api';
import { errorMessage } from '../../api/errors';
import { useAuth } from '../../auth/AuthContext';
import { isInviteCode, savePendingInvite } from '../../invite/pendingInvite';
import { Alert } from '../../ui/alert';
import { Button, Card, EmptyState, ErrorState, Loading, Screen } from '../../ui/components';
import { colors, spacing, type } from '../../ui/theme';

// Opened from https://<INVITE_HOST>/i/{code} or sharecamera://i/{code}.
export default function InviteScreen() {
  const params = useLocalSearchParams<{ code: string }>();
  const code = isInviteCode(params.code) ? params.code : null;
  const router = useRouter();
  const queryClient = useQueryClient();
  const { state, needsOnboarding } = useAuth();
  const signedIn = state.status === 'signedIn';

  const preview = useQuery({
    queryKey: ['invitePreview', code],
    queryFn: () => api.getInvitePreview(code as string),
    enabled: code !== null,
  });

  const accept = useMutation({
    mutationFn: () => api.acceptInvite(code as string),
    onSuccess: (room) => {
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      router.dismissTo('/');
      router.push(`/rooms/${room.id}`);
    },
    onError: (error) => Alert.alert('방에 들어가지 못했어요', errorMessage(error)),
  });

  async function enter() {
    if (!code) return;
    if (signedIn && !needsOnboarding) {
      accept.mutate();
      return;
    }
    // Finish login / onboarding first; the root layout continues this invite afterwards.
    await savePendingInvite(code);
    router.replace(signedIn ? '/onboarding' : '/login');
  }

  const goHome = () => router.replace(signedIn && !needsOnboarding ? '/' : signedIn ? '/onboarding' : '/login');

  if (code !== null && preview.isPending) return <Loading />;
  if (code !== null && preview.isError && !isGone(preview.error)) {
    return <ErrorState message={errorMessage(preview.error)} onRetry={() => void preview.refetch()} />;
  }
  if (!preview.data?.valid) {
    return (
      <Screen>
        <EmptyState
          title="쓸 수 없는 초대예요"
          message={'링크가 만료됐거나 새 링크로 바뀌었어요.\n친구에게 새 링크를 부탁해 주세요.'}>
          <Button title="닫기" variant="outline" size="md" onPress={goHome} style={{ marginTop: spacing.lg }} />
        </EmptyState>
      </Screen>
    );
  }

  return (
    <Screen style={{ padding: spacing.xl }}>
      <View style={{ flex: 1, justifyContent: 'center' }}>
        <Card style={{ alignItems: 'center', paddingVertical: 40, gap: spacing.sm }}>
          <Text style={type.caption}>초대받은 모임방</Text>
          <Text accessibilityRole="header" style={[type.title, { textAlign: 'center' }]}>
            {preview.data.roomName}
          </Text>
          <Text style={type.caption}>친구 {preview.data.memberCount}명이 함께하고 있어요</Text>
        </Card>
      </View>
      <View style={{ gap: spacing.xs }}>
        {!signedIn && (
          <Text style={[type.caption, { textAlign: 'center', color: colors.grey, marginBottom: spacing.sm }]}>
            로그인한 뒤 바로 이 방으로 이어져요.
          </Text>
        )}
        <Button title="방에 들어가기" onPress={() => void enter()} loading={accept.isPending} />
        <Button title="나중에 할게요" variant="text" size="sm" onPress={goHome} />
      </View>
    </Screen>
  );
}

function isGone(error: unknown): boolean {
  const code = (error as { code?: string }).code;
  return code === 'NOT_FOUND' || code === 'INVITE_INVALID';
}
