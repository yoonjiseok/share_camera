import { TextInput } from 'react-native';

import { styles } from './components';
import { colors } from './theme';

export function SearchField({
  label,
  value,
  onChange,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <TextInput
      accessibilityLabel={label}
      value={value}
      onChangeText={onChange}
      placeholder={label}
      placeholderTextColor={colors.placeholder}
      style={styles.input}
    />
  );
}
