import { View } from 'react-native';

import { Banner } from '../ui/components';
import { spacing } from '../ui/theme';
import { useNewInvite } from './useNewInvite';

// After a kick, while the link from before it still works. The server says when (creator only).
export function NewLinkSuggestion({ roomId }: { roomId: string }) {
  const { confirmNewInvite, creating } = useNewInvite(roomId);
  return (
    <View style={{ marginBottom: spacing.sm }}>
      <Banner
        tone="neutral"
        title="같은 링크로 다른 이름으로 다시 들어올 수 있어요"
        action={creating ? undefined : '새 링크 만들기'}
        onAction={confirmNewInvite}
      />
    </View>
  );
}
