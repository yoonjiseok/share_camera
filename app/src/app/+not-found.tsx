import { useRouter } from 'expo-router';

import { Button, EmptyState, Screen } from '../ui/components';
import { spacing } from '../ui/theme';

export default function NotFoundScreen() {
  const router = useRouter();
  return (
    <Screen>
      <EmptyState title="없는 화면이에요" message="주소가 바뀌었거나 잘못 입력됐어요.">
        <Button title="처음으로" size="md" style={{ marginTop: spacing.xl }} onPress={() => router.replace('/')} />
      </EmptyState>
    </Screen>
  );
}
