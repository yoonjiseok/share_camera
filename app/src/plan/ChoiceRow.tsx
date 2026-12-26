import { Pressable, Text, View } from 'react-native';

import { Icon } from '../ui/Icon';
import { colors, HAIRLINE, spacing, type } from '../ui/theme';

// One of a few choices: a text row under a hairline, ticked when chosen.
export function ChoiceRow({
  title,
  detail,
  price,
  selected,
  onPress,
}: {
  title: string;
  detail?: string;
  price?: string;
  selected: boolean;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="radio"
      // react-native-web takes aria-checked from here, not from accessibilityState.
      aria-checked={selected}
      accessibilityLabel={price ? `${title}, ${price}` : title}
      onPress={onPress}
      style={({ pressed }) => [
        {
          minHeight: 52,
          paddingVertical: spacing.md,
          flexDirection: 'row',
          alignItems: 'center',
          gap: spacing.md,
          borderBottomWidth: HAIRLINE,
          borderBottomColor: selected ? colors.ink : colors.line,
        },
        pressed && { opacity: 0.55 },
      ]}>
      <View style={{ flex: 1, gap: 2 }}>
        <Text style={selected ? type.bodyMedium : type.body}>{title}</Text>
        {price && <Text style={[type.caption, { color: colors.ink }]}>{price}</Text>}
        {detail && <Text style={type.caption}>{detail}</Text>}
      </View>
      <View style={{ width: 18 }}>{selected && <Icon name="check" size={18} color={colors.ink} />}</View>
    </Pressable>
  );
}
