import { TextInput } from 'react-native';

import { styles } from './components';
import { colors } from './theme';

export function SearchField({
  label,
  value,
  onChange,
  maxLength,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  maxLength?: number;
}) {
  return (
    <TextInput
      accessibilityLabel={label}
      value={value}
      onChangeText={onChange}
      maxLength={maxLength}
      placeholder={label}
      placeholderTextColor={colors.placeholder}
      style={styles.input}
    />
  );
}
