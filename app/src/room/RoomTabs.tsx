import { Pressable, StyleSheet, Text, View } from 'react-native';

import { colors, font, GUTTER, radius, spacing, TOUCH } from '../ui/theme';
import type { RoomTab } from './roomScreen';

// "사진 318" | "QR 초대", across the width.
export function RoomTabs({
  tab,
  photoCount,
  onChange,
}: {
  tab: RoomTab;
  // Of the gathering on the photos tab; left out when there is none.
  photoCount?: number;
  onChange: (tab: RoomTab) => void;
}) {
  const items: [RoomTab, string][] = [
    ['photos', photoCount === undefined ? '사진' : `사진 ${photoCount}`],
    ['qr', 'QR 초대'],
  ];
  return (
    <View style={styles.track}>
      {items.map(([value, label]) => {
        const selected = tab === value;
        return (
          <Pressable
            key={value}
            accessibilityRole="button"
            aria-pressed={selected}
            onPress={() => onChange(value)}
            style={({ pressed }) => [styles.segment, selected && styles.selected, pressed && { opacity: 0.6 }]}>
            <Text
              style={{
                fontFamily: selected ? font.medium : font.regular,
                fontSize: 14,
                letterSpacing: -0.2,
                color: selected ? colors.ink : colors.grey,
              }}>
              {label}
            </Text>
          </Pressable>
        );
      })}
    </View>
  );
}

const styles = StyleSheet.create({
  track: {
    flexDirection: 'row',
    marginHorizontal: GUTTER,
    marginVertical: spacing.xs,
    padding: spacing.xs,
    borderRadius: radius.control,
    backgroundColor: colors.wash,
  },
  segment: { flex: 1, minHeight: TOUCH, alignItems: 'center', justifyContent: 'center', borderRadius: 6 },
  selected: { backgroundColor: colors.surface, boxShadow: '0 1px 3px rgba(22, 22, 26, 0.10)' },
});
