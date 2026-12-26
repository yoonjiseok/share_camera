import { Pressable, Text, View } from 'react-native';

import { Icon } from './Icon';
import { colors, spacing, TOUCH, type } from './theme';

// The required "14 or older" confirmation.
export function AgeCheck({ checked, onToggle }: { checked: boolean; onToggle: () => void }) {
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityState={{ checked }}
      aria-checked={checked}
      onPress={onToggle}
      style={{ minHeight: TOUCH, flexDirection: 'row', alignItems: 'center', gap: spacing.md }}>
      <View
        style={{
          width: 20,
          height: 20,
          borderRadius: 10,
          borderWidth: 1,
          borderColor: checked ? colors.ink : colors.lineStrong,
          backgroundColor: checked ? colors.ink : colors.surface,
          alignItems: 'center',
          justifyContent: 'center',
        }}>
        {checked && <Icon name="check" size={12} color={colors.surface} strokeWidth={2} />}
      </View>
      <Text style={type.body}>만 14세 이상이에요 (필수)</Text>
    </Pressable>
  );
}
