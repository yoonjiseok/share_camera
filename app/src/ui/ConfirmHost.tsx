import { useSyncExternalStore } from 'react';
import { Text, View } from 'react-native';

import { confirmations } from './alert';
import { Button, Sheet } from './components';
import { spacing, type } from './theme';

const VARIANTS = { default: 'primary', destructive: 'danger', cancel: 'text' } as const;

// The sheet behind Alert.alert with choices.
export function ConfirmHost() {
  const request = useSyncExternalStore(confirmations.subscribe, confirmations.current, confirmations.current);
  // Mounted only while asking, so it is stacked above whatever opened it.
  if (!request) return null;
  // The action first, leaving it last.
  const buttons = [...request.buttons].sort((a, b) => Number(a.style === 'cancel') - Number(b.style === 'cancel'));
  return (
    <Sheet visible title={request.title} onClose={() => confirmations.answer()}>
      {request.message && <Text style={[type.caption, { marginBottom: spacing.lg }]}>{request.message}</Text>}
      <View style={{ gap: spacing.xs }}>
        {buttons.map((button) => (
          <Button
            key={button.text}
            title={button.text ?? '확인'}
            size="md"
            variant={VARIANTS[button.style ?? 'default']}
            onPress={() => confirmations.answer(button)}
          />
        ))}
      </View>
    </Sheet>
  );
}
