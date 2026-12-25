import { type ReactNode, useState } from 'react';
import {
  ActivityIndicator,
  KeyboardAvoidingView,
  Modal,
  Platform,
  Pressable,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  View,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import { SafeAreaView } from 'react-native-safe-area-context';

import { Icon, type IconName } from './Icon';
import { colors, font, radius, spacing, TOUCH, type } from './theme';

export function Screen({
  children,
  tone = 'canvas',
  style,
}: {
  children: ReactNode;
  tone?: 'canvas' | 'surface' | 'night';
  style?: StyleProp<ViewStyle>;
}) {
  const backgroundColor =
    tone === 'night' ? colors.night : tone === 'surface' ? colors.surface : colors.canvas;
  return <SafeAreaView style={[styles.screen, { backgroundColor }, style]}>{children}</SafeAreaView>;
}

type HeaderProps = {
  title?: string;
  subtitle?: string;
  onBack?: () => void;
  backIcon?: 'back' | 'close';
  right?: ReactNode;
  dark?: boolean;
};

export function Header({ title, subtitle, onBack, backIcon = 'back', right, dark }: HeaderProps) {
  const ink = dark ? colors.nightText : colors.ink;
  return (
    <View style={styles.header}>
      {onBack && (
        <IconButton
          name={backIcon}
          label={backIcon === 'close' ? '닫기' : '뒤로'}
          color={ink}
          onPress={onBack}
        />
      )}
      <View style={styles.headerText}>
        {title !== undefined && (
          <Text accessibilityRole="header" numberOfLines={1} style={[type.heading, { color: ink }]}>
            {title}
          </Text>
        )}
        {subtitle !== undefined && (
          <Text numberOfLines={1} style={[type.caption, dark && { color: colors.nightMuted }]}>
            {subtitle}
          </Text>
        )}
      </View>
      {right}
    </View>
  );
}

type IconButtonProps = {
  name: IconName;
  label: string;
  onPress: () => void;
  color?: string;
  background?: string;
  size?: number;
  disabled?: boolean;
  filled?: boolean;
  strokeWidth?: number;
};

export function IconButton({
  name,
  label,
  onPress,
  color = colors.ink,
  background,
  size = TOUCH,
  disabled,
  filled,
  strokeWidth,
}: IconButtonProps) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        styles.iconButton,
        { width: size, height: size, borderRadius: size / 2, backgroundColor: background },
        (pressed || disabled) && { opacity: 0.5 },
      ]}>
      <Icon name={name} color={color} size={Math.min(24, size * 0.55)} filled={filled} strokeWidth={strokeWidth} />
    </Pressable>
  );
}

type ButtonProps = {
  title: string;
  onPress: () => void;
  // accent: the one main action of a screen. dark / outline / surface: secondary. text: quiet.
  variant?: 'accent' | 'dark' | 'outline' | 'surface' | 'text' | 'danger';
  size?: 'lg' | 'md' | 'sm';
  icon?: IconName;
  disabled?: boolean;
  loading?: boolean;
  style?: StyleProp<ViewStyle>;
};

export function Button({
  title,
  onPress,
  variant = 'accent',
  size = 'lg',
  icon,
  disabled,
  loading,
  style,
}: ButtonProps) {
  const inactive = disabled || loading;
  const filled = variant === 'accent' || variant === 'dark';
  const textColor = filled
    ? colors.surface
    : variant === 'danger'
      ? colors.danger
      : variant === 'text'
        ? colors.grey
        : colors.ink;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ disabled: inactive, busy: loading }}
      disabled={inactive}
      onPress={onPress}
      style={({ pressed }) => [
        styles.button,
        size === 'lg' && { minHeight: 56 },
        size === 'md' && { minHeight: 48 },
        size === 'sm' && { minHeight: TOUCH, paddingHorizontal: 14, borderRadius: radius.pill },
        variant === 'accent' && { backgroundColor: pressed ? colors.accentPressed : colors.accent },
        variant === 'dark' && { backgroundColor: colors.ink },
        variant === 'surface' && { backgroundColor: colors.surface },
        (variant === 'outline' || variant === 'danger') && styles.buttonOutline,
        pressed && variant !== 'accent' && { opacity: 0.7 },
        inactive && { opacity: 0.45 },
        style,
      ]}>
      {loading ? (
        <ActivityIndicator color={textColor} />
      ) : (
        <>
          {icon && <Icon name={icon} color={textColor} size={20} />}
          <Text
            numberOfLines={1}
            style={{
              fontFamily: size === 'lg' || filled ? font.bold : font.medium,
              fontSize: size === 'lg' ? 17 : size === 'md' ? 15 : 14,
              color: textColor,
            }}>
            {title}
          </Text>
        </>
      )}
    </Pressable>
  );
}

export function Card({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[styles.card, style]}>{children}</View>;
}

export function SectionTitle({ children }: { children: string }) {
  return (
    <Text accessibilityRole="header" style={[type.label, { marginTop: spacing.sm, marginLeft: spacing.xs }]}>
      {children}
    </Text>
  );
}

export function Avatar({
  nickname,
  color,
  size = 32,
}: {
  nickname: string | null;
  color: string | null;
  size?: number;
}) {
  return (
    <View
      aria-hidden
      style={[
        styles.avatar,
        { width: size, height: size, borderRadius: size / 2, backgroundColor: color ?? colors.line },
      ]}>
      <Text style={{ fontFamily: font.bold, fontSize: Math.round(size * 0.4), color: colors.ink }}>
        {nickname?.slice(0, 1) ?? ''}
      </Text>
    </View>
  );
}

export function Chip({
  label,
  selected,
  onPress,
  icon,
}: {
  label: string;
  selected?: boolean;
  onPress: () => void;
  icon?: IconName;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[styles.chip, selected && { backgroundColor: colors.ink }]}>
      {icon && <Icon name={icon} size={16} color={selected ? colors.surface : colors.ink} />}
      <Text
        style={{
          fontFamily: selected ? font.bold : font.medium,
          fontSize: 13,
          color: selected ? colors.surface : colors.ink,
        }}>
        {label}
      </Text>
    </Pressable>
  );
}

// A list row: at least 52pt tall, with an optional hairline under it.
export function Row({
  children,
  onPress,
  last,
  label,
}: {
  children: ReactNode;
  onPress?: () => void;
  last?: boolean;
  label?: string;
}) {
  const style = [styles.row, !last && styles.rowLine];
  if (!onPress) return <View style={style}>{children}</View>;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      style={({ pressed }) => [style, pressed && { opacity: 0.6 }]}>
      {children}
    </Pressable>
  );
}

export function SwitchRow({
  title,
  description,
  value,
  onChange,
  disabled,
  last,
}: {
  title: string;
  description?: string;
  value: boolean;
  onChange: (value: boolean) => void;
  disabled?: boolean;
  last?: boolean;
}) {
  return (
    <Row last={last}>
      <View style={{ flex: 1, paddingVertical: spacing.sm }}>
        <Text style={type.bodyMedium}>{title}</Text>
        {description && <Text style={type.caption}>{description}</Text>}
      </View>
      <Switch
        accessibilityLabel={title}
        value={value}
        onValueChange={onChange}
        disabled={disabled}
        trackColor={{ true: colors.accent, false: colors.lineStrong }}
        thumbColor={colors.surface}
        {...(Platform.OS === 'web' ? { activeThumbColor: colors.surface } : null)}
      />
    </Row>
  );
}

export function Centered({ children, dark }: { children: ReactNode; dark?: boolean }) {
  return (
    <View style={[styles.centered, { backgroundColor: dark ? colors.night : colors.canvas }]}>
      {children}
    </View>
  );
}

export function Loading({ dark }: { dark?: boolean }) {
  return (
    <Centered dark={dark}>
      <ActivityIndicator accessibilityLabel="불러오는 중" color={dark ? colors.nightText : colors.accent} />
    </Centered>
  );
}

export function ErrorState({
  message,
  onRetry,
  dark,
}: {
  message: string;
  onRetry: () => void;
  dark?: boolean;
}) {
  return (
    <Centered dark={dark}>
      <Icon name="alert" size={28} color={dark ? colors.nightMuted : colors.grey} />
      <Text style={[type.body, styles.centerText, { color: dark ? colors.nightMuted : colors.grey }]}>
        {message}
      </Text>
      <Button title="다시 시도" variant={dark ? 'surface' : 'outline'} size="md" onPress={onRetry} />
    </Centered>
  );
}

export function EmptyState({
  title,
  message,
  children,
}: {
  title: string;
  message?: string;
  children?: ReactNode;
}) {
  return (
    <View style={styles.empty}>
      <Text style={[type.heading, styles.centerText]}>{title}</Text>
      {message && <Text style={[type.caption, styles.centerText, { fontSize: 14 }]}>{message}</Text>}
      {children}
    </View>
  );
}

// Tinted notice with an optional action on the right (limit and lock notices).
export function Banner({
  title,
  message,
  action,
  onAction,
  tone = 'accent',
}: {
  title: string;
  message?: string;
  action?: string;
  onAction?: () => void;
  tone?: 'accent' | 'neutral';
}) {
  const ink = tone === 'accent' ? colors.accentInk : colors.ink;
  return (
    <View style={[styles.banner, { backgroundColor: tone === 'accent' ? colors.accentTint : colors.surface }]}>
      <View style={{ flex: 1 }}>
        <Text style={[type.label, { color: ink }]}>{title}</Text>
        {message && <Text style={[type.caption, { color: tone === 'accent' ? ink : colors.grey }]}>{message}</Text>}
      </View>
      {action && onAction && (
        <Button title={action} size="sm" variant={tone === 'accent' ? 'accent' : 'dark'} onPress={onAction} />
      )}
    </View>
  );
}

// Bottom sheet for short menus and choices.
export function Sheet({
  visible,
  title,
  onClose,
  children,
}: {
  visible: boolean;
  title?: string;
  onClose: () => void;
  children: ReactNode;
}) {
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose}>
      <Pressable accessibilityLabel="닫기" style={styles.sheetBackdrop} onPress={onClose} />
      <SafeAreaView edges={['bottom']} style={styles.sheet}>
        {title && <Text style={[type.heading, { marginBottom: spacing.sm }]}>{title}</Text>}
        {children}
      </SafeAreaView>
    </Modal>
  );
}

export function SheetItem({
  title,
  icon,
  onPress,
  danger,
}: {
  title: string;
  icon?: IconName;
  onPress: () => void;
  danger?: boolean;
}) {
  const color = danger ? colors.danger : colors.ink;
  return (
    <Pressable
      accessibilityRole="button"
      onPress={onPress}
      style={({ pressed }) => [styles.sheetItem, pressed && { opacity: 0.6 }]}>
      {icon && <Icon name={icon} size={22} color={color} />}
      <Text style={[type.bodyMedium, { fontSize: 16, color }]}>{title}</Text>
    </Pressable>
  );
}

type TextPromptProps = {
  visible: boolean;
  title: string;
  message?: string;
  placeholder: string;
  initialValue?: string;
  maxLength: number;
  submitLabel: string;
  loading?: boolean;
  onSubmit: (value: string) => void;
  onClose: () => void;
};

// Single-line text prompt. Alert.prompt is iOS only, so this covers every platform.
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
  message,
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
        <Text style={type.heading}>{title}</Text>
        {message && <Text style={type.caption}>{message}</Text>}
        <TextInput
          autoFocus
          accessibilityLabel={placeholder}
          value={value}
          onChangeText={setValue}
          placeholder={placeholder}
          placeholderTextColor={colors.grey}
          maxLength={maxLength}
          returnKeyType="done"
          onSubmitEditing={() => trimmed && onSubmit(trimmed)}
          style={styles.input}
        />
        <View style={{ flexDirection: 'row', gap: spacing.sm }}>
          <Button title="취소" variant="outline" size="md" onPress={onClose} style={{ flex: 1 }} />
          <Button
            title={submitLabel}
            variant="dark"
            size="md"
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
  screen: { flex: 1 },
  header: {
    minHeight: 56,
    paddingHorizontal: spacing.md,
    paddingTop: spacing.sm,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.xs,
  },
  headerText: { flex: 1, minWidth: 0, paddingHorizontal: spacing.xs },
  iconButton: { alignItems: 'center', justifyContent: 'center' },
  button: {
    paddingHorizontal: spacing.xl,
    borderRadius: radius.lg,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: spacing.sm,
  },
  buttonOutline: { borderWidth: 1, borderColor: colors.lineStrong, backgroundColor: 'transparent' },
  card: { backgroundColor: colors.surface, borderRadius: radius.card, padding: spacing.lg, gap: spacing.md },
  list: { backgroundColor: colors.surface, borderRadius: radius.card, paddingHorizontal: spacing.lg },
  avatar: { alignItems: 'center', justifyContent: 'center' },
  chip: {
    minHeight: TOUCH,
    paddingHorizontal: 14,
    borderRadius: radius.pill,
    backgroundColor: colors.surface,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  row: { minHeight: 52, flexDirection: 'row', alignItems: 'center', gap: spacing.md },
  rowLine: { borderBottomWidth: 1, borderBottomColor: colors.line },
  centered: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: 32, gap: spacing.lg },
  centerText: { textAlign: 'center' },
  empty: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: 32, gap: spacing.sm },
  banner: {
    borderRadius: radius.lg,
    paddingVertical: spacing.md,
    paddingHorizontal: spacing.lg,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
  },
  content: { padding: spacing.lg, gap: spacing.md },
  input: {
    minHeight: 52,
    borderWidth: 1,
    borderColor: colors.lineStrong,
    borderRadius: radius.md,
    paddingHorizontal: spacing.lg,
    fontFamily: font.regular,
    fontSize: 16,
    color: colors.ink,
    backgroundColor: colors.surface,
  },
  backdrop: { flex: 1, justifyContent: 'center', padding: spacing.xxl, backgroundColor: colors.scrim },
  prompt: { backgroundColor: colors.surface, borderRadius: radius.xl, padding: spacing.xxl, gap: spacing.lg },
  sheetBackdrop: { flex: 1, backgroundColor: colors.scrim },
  sheet: {
    backgroundColor: colors.surface,
    borderTopLeftRadius: radius.xl,
    borderTopRightRadius: radius.xl,
    paddingHorizontal: spacing.xl,
    paddingTop: spacing.xl,
    paddingBottom: spacing.lg,
  },
  sheetItem: { minHeight: 52, flexDirection: 'row', alignItems: 'center', gap: spacing.md },
});
