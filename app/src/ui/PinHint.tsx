import { useState } from 'react';
import { Text, View } from 'react-native';

import { useAuth } from '../auth/AuthContext';
import { dismissPinHint, pinHintDismissed, wantsPinHint } from '../auth/pinHint';
import { Button, IconButton } from './components';
import { PinPrompt } from './PinPrompt';
import { GUTTER, spacing, type } from './theme';

// One quiet line for a participant who has no way back from another device.
export function PinHint() {
  const { state } = useAuth();
  const [dismissed, setDismissed] = useState(() => pinHintDismissed());
  const [open, setOpen] = useState(false);
  const wanted = state.status === 'signedIn' && wantsPinHint(state.user, dismissed);
  if (!wanted && !open) return null;
  return (
    <>
      <View style={{ flexDirection: 'row', alignItems: 'center', gap: spacing.sm, paddingLeft: GUTTER, paddingRight: spacing.sm }}>
        <Text style={[type.caption, { flex: 1 }]}>다른 기기에서도 이어 쓰려면</Text>
        <Button title="비밀번호 정하기" variant="text" size="sm" onPress={() => setOpen(true)} />
        <IconButton
          name="close"
          label="비밀번호 안내 닫기"
          onPress={() => {
            dismissPinHint();
            setDismissed(true);
          }}
        />
      </View>
      <PinPrompt visible={open} onClose={() => setOpen(false)} />
    </>
  );
}
