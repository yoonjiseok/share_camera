import { type ReactNode, useState } from 'react';
import {
  ActivityIndicator,
  KeyboardAvoidingView,
  Modal,
  Platform,
  Pressable,
  StyleSheet,
  Text,
  TextInput,
  View,
  type ViewStyle,
} from 'react-native';

import { colors, radius, spacing } from './theme';

type ButtonProps = {
  title: string;
  onPress: () => void;
  variant?: 'primary' | 'secondary' | 'danger';
  disabled?: boolean;
  loading?: boolean;
  style?: ViewStyle;
};

export function Button({ title, onPress, variant = 'primary', disabled, loading, style }: ButtonProps) {
  const inactive = disabled || loading;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ disabled: inactive }}
      disabled={inactive}
      onPress={onPress}
      style={({ pressed }) => [
        styles.button,
        variant === 'primary' && { backgroundColor: pressed ? colors.primaryPressed : colors.primary },
        variant !== 'primary' && styles.buttonOutline,
        inactive && styles.buttonInactive,
        style,
      ]}>
      {loading ? (
        <ActivityIndicator color={variant === 'primary' ? colors.surface : colors.primary} />
      ) : (
        <Text
          style={[
            styles.buttonText,
            variant === 'secondary' && { color: colors.text },
            variant === 'danger' && { color: colors.danger },
          ]}>
          {title}
        </Text>
      )}
    </Pressable>
  );
}

export function Card({ children, style }: { children: ReactNode; style?: ViewStyle }) {
  return <View style={[styles.card, style]}>{children}</View>;
}

export function SectionTitle({ children }: { children: string }) {
  return <Text style={styles.sectionTitle}>{children}</Text>;
}

export function Avatar({ nickname, color, size = 40 }: {
  nickname: string | null;
  color: string | null;
  size?: number;
}) {
  return (
    <View
      style={[
        styles.avatar,
        { width: size, height: size, borderRadius: size / 2, backgroundColor: color ?? colors.border },
      ]}>
      <Text style={[styles.avatarText, { fontSize: size * 0.42 }]}>{nickname?.slice(0, 1) ?? ''}</Text>
    </View>
  );
}

export function Centered({ children }: { children: ReactNode }) {
  return <View style={styles.centered}>{children}</View>;
}

export function Loading() {
  return (
    <Centered>
      <ActivityIndicator color={colors.primary} />
    </Centered>
  );
}

export function ErrorState({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <Centered>
      <Text style={styles.message}>{message}</Text>
      <Button title="다시 시도" variant="secondary" onPress={onRetry} style={{ alignSelf: 'center' }} />
    </Centered>
  );
}

type TextPromptProps = {
  visible: boolean;
  title: string;
  placeholder: string;
  initialValue?: string;
  maxLength: number;
  submitLabel: string;
  loading?: boolean;
  onSubmit: (value: string) => void;
  onClose: () => void;
};

// Single-line text prompt. Alert.prompt is iOS only, so this covers both platforms.
export function TextPrompt(props: TextPromptProps) {
  return (
    <Modal visible={props.visible} transparent animationType="fade" onRequestClose={props.onClose}>
      {/* Mounted only while open, so the input starts from initialValue each time. */}
      {props.visible && <TextPromptBody {...props} />}
    </Modal>
  );
}

function TextPromptBody({
  title,
  placeholder,
  initialValue = '',
  maxLength,
  submitLabel,
  loading,
  onSubmit,
  onClose,
}: TextPromptProps) {
  const [value, setValue] = useState(initialValue);
  const trimmed = value.trim();

  return (
    <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.backdrop}>
      <View style={styles.prompt}>
        <Text style={styles.promptTitle}>{title}</Text>
        <TextInput
          autoFocus
          value={value}
          onChangeText={setValue}
          placeholder={placeholder}
          placeholderTextColor={colors.textMuted}
          maxLength={maxLength}
          returnKeyType="done"
          onSubmitEditing={() => trimmed && onSubmit(trimmed)}
          style={styles.input}
        />
        <View style={styles.promptActions}>
          <Button title="취소" variant="secondary" onPress={onClose} style={{ flex: 1 }} />
          <Button
            title={submitLabel}
            onPress={() => onSubmit(trimmed)}
            disabled={!trimmed}
            loading={loading}
            style={{ flex: 1 }}
          />
        </View>
      </View>
    </KeyboardAvoidingView>
  );
}

export const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  content: { padding: spacing.md, gap: spacing.md },
  button: {
    minHeight: 52,
    paddingHorizontal: spacing.lg,
    borderRadius: radius.md,
    alignItems: 'center',
    justifyContent: 'center',
  },
  buttonOutline: { backgroundColor: colors.surface, borderWidth: 1, borderColor: colors.border },
  buttonInactive: { opacity: 0.5 },
  buttonText: { color: colors.surface, fontSize: 16, fontWeight: '600' },
  card: {
    backgroundColor: colors.surface,
    borderRadius: radius.lg,
    borderWidth: 1,
    borderColor: colors.border,
    padding: spacing.md,
    gap: spacing.sm,
  },
  sectionTitle: { fontSize: 14, fontWeight: '600', color: colors.textMuted },
  title: { fontSize: 24, fontWeight: '700', color: colors.text },
  body: { fontSize: 16, color: colors.text },
  muted: { fontSize: 14, color: colors.textMuted },
  message: { fontSize: 15, color: colors.textMuted, textAlign: 'center', lineHeight: 22 },
  row: { flexDirection: 'row', alignItems: 'center', gap: spacing.sm },
  avatar: { alignItems: 'center', justifyContent: 'center' },
  avatarText: { color: colors.surface, fontWeight: '700' },
  centered: {
    flex: 1,
    alignItems: 'center',
    justifyContent: 'center',
    padding: spacing.xl,
    gap: spacing.md,
    backgroundColor: colors.background,
  },
  input: {
    minHeight: 52,
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: radius.md,
    paddingHorizontal: spacing.md,
    fontSize: 16,
    color: colors.text,
    backgroundColor: colors.surface,
  },
  backdrop: {
    flex: 1,
    justifyContent: 'center',
    padding: spacing.lg,
    backgroundColor: 'rgba(43, 35, 32, 0.4)',
  },
  prompt: {
    backgroundColor: colors.surface,
    borderRadius: radius.lg,
    padding: spacing.lg,
    gap: spacing.md,
  },
  promptTitle: { fontSize: 18, fontWeight: '700', color: colors.text },
  promptActions: { flexDirection: 'row', gap: spacing.sm },
});
