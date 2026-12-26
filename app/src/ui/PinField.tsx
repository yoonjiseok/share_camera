import { TextInput } from 'react-native';

import { cleanPin, PIN_LENGTH } from '../auth/pin';
import { styles } from './components';
import { colors } from './theme';

type Props = {
  value: string;
  onChange: (value: string) => void;
  label: string;
  placeholder: string;
  // 'new-password' while choosing one, 'current-password' while proving it.
  autoComplete?: 'new-password' | 'current-password';
  autoFocus?: boolean;
  onSubmit?: () => void;
};

// Masked, numeric keypad, six digits at most.
export function PinField({ value, onChange, label, placeholder, autoComplete = 'new-password', autoFocus, onSubmit }: Props) {
  return (
    <TextInput
      accessibilityLabel={label}
      value={value}
      onChangeText={(text) => onChange(cleanPin(text))}
      placeholder={placeholder}
      placeholderTextColor={colors.placeholder}
      secureTextEntry
      inputMode="numeric"
      autoComplete={autoComplete}
      maxLength={PIN_LENGTH}
      autoFocus={autoFocus}
      onSubmitEditing={onSubmit}
      style={styles.input}
    />
  );
}
