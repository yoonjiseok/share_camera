import { Text, View } from 'react-native';

import { colors, font, HAIRLINE, spacing, type } from '../ui/theme';

// The browser's own date picker, underlined like the other fields. `min` and `value` are
// calendar dates ("2026-12-27").
export function DateField({
  label,
  value,
  min,
  onChange,
}: {
  label: string;
  value: string;
  min: string;
  onChange: (value: string) => void;
}) {
  return (
    <View style={{ gap: spacing.xs }}>
      <Text style={type.label}>{label}</Text>
      <input
        type="date"
        aria-label={label}
        value={value}
        min={min}
        onChange={(event) => onChange(event.target.value)}
        style={{
          height: 48,
          width: '100%',
          border: 'none',
          borderBottom: `${HAIRLINE}px solid ${colors.ink}`,
          borderRadius: 0,
          background: 'transparent',
          padding: 0,
          fontFamily: font.regular,
          fontSize: 16,
          color: colors.ink,
        }}
      />
      {value !== '' && value < min && <Text style={type.small}>오늘이나 그 뒤의 날짜를 골라 주세요.</Text>}
    </View>
  );
}
