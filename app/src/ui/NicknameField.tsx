import { type ComponentRef, useEffect, useRef } from 'react';
import { Text, TextInput, View } from 'react-native';

import { NICKNAME_MAX_LENGTH } from '../constants';
import { styles } from './components';
import { colors, spacing, type } from './theme';

// The nickname input with the server's refusal under it. A new refusal takes the focus back
// to the field: clear `error` when sending again.
export function NicknameField({
  value,
  onChange,
  error,
  autoFocus,
}: {
  value: string;
  onChange: (value: string) => void;
  error?: string | null;
  autoFocus?: boolean;
}) {
  const input = useRef<ComponentRef<typeof TextInput>>(null);
  useEffect(() => {
    if (error) input.current?.focus();
  }, [error]);
  return (
    <View style={{ gap: spacing.xs }}>
      <Text style={type.label}>닉네임</Text>
      <TextInput
        ref={input}
        accessibilityLabel="닉네임"
        aria-invalid={Boolean(error)}
        value={value}
        onChangeText={onChange}
        placeholder="친구들이 알아볼 이름"
        placeholderTextColor={colors.placeholder}
        maxLength={NICKNAME_MAX_LENGTH}
        autoFocus={autoFocus}
        style={styles.input}
      />
      {error ? (
        <Text accessibilityLiveRegion="polite" role="alert" style={[type.small, { color: colors.danger }]}>
          {error}
        </Text>
      ) : null}
    </View>
  );
}
