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
import { colors, font, GUTTER, HAIRLINE, radius, spacing, TOUCH, type } from './theme';

export function Screen({
  children,
  tone = 'surface',
  style,
}: {
  children: ReactNode;
  tone?: 'surface' | 'night';
  style?: StyleProp<ViewStyle>;
}) {
  const backgroundColor = tone === 'night' ? colors.night : colors.surface;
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
          <Text numberOfLines={1} style={[type.small, dark && { color: colors.nightMuted }]}>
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
  size?: number;
  disabled?: boolean;
  filled?: boolean;
  strokeWidth?: number;
};

// A bare icon with a 44pt touch target. No background: the icon is the control.
export function IconButton({
  name,
  label,
  onPress,
  color = colors.ink,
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
        { width: size, height: size },
        (pressed || disabled) && { opacity: 0.45 },
      ]}>
      <Icon name={name} color={color} size={22} filled={filled} strokeWidth={strokeWidth} />
    </Pressable>
  );
}

type ButtonProps = {
  title: string;
  onPress: () => void;
  // primary: ink, the one main action of a screen. outline / text: secondary.
  // light / outlineLight: the same on dark (camera, viewer) surfaces.
  variant?: 'primary' | 'outline' | 'text' | 'danger' | 'light' | 'outlineLight';
  size?: 'lg' | 'md' | 'sm';
  icon?: IconName;
  // Read out instead of the title, for buttons that repeat in a list.
  label?: string;
  disabled?: boolean;
  loading?: boolean;
  style?: StyleProp<ViewStyle>;
};

export function Button({
  title,
  onPress,
  variant = 'primary',
  size = 'lg',
  icon,
  label,
  disabled,
  loading,
  style,
}: ButtonProps) {
  const inactive = disabled || loading;
  const quiet = variant === 'text' || variant === 'danger';
  const textColor =
    variant === 'primary'
      ? colors.surface
      : variant === 'danger'
        ? colors.danger
        : variant === 'text'
          ? colors.grey
          : variant === 'outlineLight'
            ? colors.nightText
            : colors.ink;
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: inactive, busy: loading }}
      disabled={inactive}
      // Small buttons are drawn slimmer than a touch target; the slop makes up the difference.
      hitSlop={size === 'sm' && !quiet ? 4 : undefined}
      onPress={onPress}
      style={({ pressed }) => [
        styles.button,
        size === 'lg' && { minHeight: 52 },
        size === 'md' && { minHeight: 46 },
        size === 'sm' && (quiet ? styles.buttonSmallQuiet : styles.buttonSmall),
        variant === 'primary' && { backgroundColor: colors.ink },
        variant === 'light' && { backgroundColor: colors.surface },
        variant === 'outline' && styles.buttonOutline,
        variant === 'outlineLight' && [styles.buttonOutline, { borderColor: colors.nightLine }],
        quiet && { paddingHorizontal: spacing.md },
        pressed && { opacity: quiet ? 0.5 : 0.8 },
        inactive && { opacity: 0.35 },
        style,
      ]}>
      {loading ? (
        <ActivityIndicator size="small" color={textColor} />
      ) : (
        <>
          {icon && <Icon name={icon} color={textColor} size={18} />}
          <Text
            numberOfLines={1}
            style={{
              fontFamily: quiet ? font.regular : font.medium,
              fontSize: size === 'lg' ? 15 : size === 'md' ? 14 : 13,
              letterSpacing: -0.2,
              color: textColor,
            }}>
            {title}
          </Text>
        </>
      )}
    </Pressable>
  );
}

// Text and controls sit inside the page gutter; photos do not.
export function Section({ children, style }: { children: ReactNode; style?: StyleProp<ViewStyle> }) {
  return <View style={[styles.section, style]}>{children}</View>;
}

export function Divider({ inset = true }: { inset?: boolean }) {
  return <View style={[styles.divider, inset && { marginHorizontal: GUTTER }]} />;
}

export function SectionTitle({ children }: { children: string }) {
  return (
    <Text accessibilityRole="header" style={[type.label, styles.sectionTitle]}>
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
      <Text style={{ fontFamily: font.medium, fontSize: Math.round(size * 0.4), color: colors.ink }}>
        {nickname?.slice(0, 1) ?? ''}
      </Text>
    </View>
  );
}

// A slim pill inside a full-height touch target.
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
      style={({ pressed }) => [styles.chipTarget, pressed && { opacity: 0.55 }]}>
      <View style={[styles.chip, selected && { backgroundColor: colors.ink, borderColor: colors.ink }]}>
        {icon && <Icon name={icon} size={14} color={selected ? colors.surface : colors.ink} />}
        <Text
          style={{
            fontFamily: selected ? font.medium : font.regular,
            fontSize: 13,
            letterSpacing: -0.1,
            color: selected ? colors.surface : colors.ink,
          }}>
          {label}
        </Text>
      </View>
    </Pressable>
  );
}

// A list row: at least 56pt tall, with an optional hairline under it.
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
      style={({ pressed }) => [style, pressed && { opacity: 0.5 }]}>
      {children}
    </Pressable>
  );
}

// "모임 중": the one place, besides hearts, where the rose accent appears.
export function LiveMark({ dark }: { dark?: boolean }) {
  const color = dark ? colors.live : colors.accent;
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 5 }}>
      <View style={{ width: 6, height: 6, borderRadius: 3, backgroundColor: color }} />
      <Text style={{ fontFamily: font.medium, fontSize: 12, lineHeight: 18, color }}>모임 중</Text>
    </View>
  );
}

export function Chevron({ color = colors.faint }: { color?: string }) {
  return <Icon name="chevron" size={16} color={color} />;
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
      <View style={{ flex: 1, paddingVertical: spacing.md }}>
        <Text style={type.body}>{title}</Text>
        {description && <Text style={type.caption}>{description}</Text>}
      </View>
      <Switch
        accessibilityLabel={title}
        value={value}
        onValueChange={onChange}
        disabled={disabled}
        trackColor={{ true: colors.ink, false: colors.lineStrong }}
        thumbColor={colors.surface}
        ios_backgroundColor={colors.lineStrong}
        {...(Platform.OS === 'web' ? { activeThumbColor: colors.surface } : null)}
      />
    </Row>
  );
}

export function Centered({ children, dark }: { children: ReactNode; dark?: boolean }) {
  return (
    <View style={[styles.centered, { backgroundColor: dark ? colors.night : colors.surface }]}>
      {children}
    </View>
  );
}

export function Loading({ dark }: { dark?: boolean }) {
  return (
    <Centered dark={dark}>
      <ActivityIndicator
        accessibilityLabel="불러오는 중"
        size="small"
        color={dark ? colors.nightMuted : colors.grey}
      />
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
      <Text style={[type.body, styles.centerText, { color: dark ? colors.nightMuted : colors.grey }]}>
        {message}
      </Text>
      <Button title="다시 시도" variant={dark ? 'outlineLight' : 'outline'} size="md" onPress={onRetry} />
    </Centered>
  );
}

// One short line, an optional second one, and at most one action. Lots of air.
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
      {message && <Text style={[type.caption, styles.centerText, { fontSize: 14, lineHeight: 22 }]}>{message}</Text>}
      {children}
    </View>
  );
}

// A text-led notice with an optional action (limit, lock and subscription notices).
// accent: a very light rose strip, edge to edge. neutral: plain text between hairlines.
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
  const accent = tone === 'accent';
  const ink = accent ? colors.accentInk : colors.ink;
  return (
    <View style={accent ? styles.bannerAccent : styles.bannerNeutral}>
      <View style={styles.bannerTop}>
        <Text style={[type.bodyMedium, { flex: 1, fontSize: 14, lineHeight: 21, color: ink }]}>{title}</Text>
        {action && onAction && (
          <Pressable
            accessibilityRole="button"
            onPress={onAction}
            // The link is drawn as one line of text; the slop makes it a full touch target.
            hitSlop={{ top: 12, bottom: 12, left: 12, right: 12 }}
            style={({ pressed }) => [styles.bannerAction, pressed && { opacity: 0.5 }]}>
            <Text style={{ fontFamily: font.medium, fontSize: 13, lineHeight: 21, letterSpacing: -0.1, color: ink }}>
              {action}
            </Text>
            <Icon name="chevron" size={13} color={ink} />
          </Pressable>
        )}
      </View>
      {message && <Text style={[type.caption, accent && { color: colors.accentInk }]}>{message}</Text>}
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
        <View aria-hidden style={styles.sheetGrip} />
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
      style={({ pressed }) => [styles.sheetItem, pressed && { opacity: 0.5 }]}>
      {icon && <Icon name={icon} size={20} color={color} />}
      <Text style={[type.body, { color }]}>{title}</Text>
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
        <View style={{ gap: spacing.xs }}>
          <Text style={type.heading}>{title}</Text>
          {message && <Text style={type.caption}>{message}</Text>}
        </View>
        <TextInput
          autoFocus
          accessibilityLabel={placeholder}
          value={value}
          onChangeText={setValue}
          placeholder={placeholder}
          placeholderTextColor={colors.placeholder}
          maxLength={maxLength}
          returnKeyType="done"
          onSubmitEditing={() => trimmed && onSubmit(trimmed)}
          style={styles.input}
        />
        <View style={{ flexDirection: 'row', gap: spacing.sm, marginTop: spacing.sm }}>
          <Button title="취소" variant="outline" size="md" onPress={onClose} style={{ flex: 1 }} />
          <Button
            title={submitLabel}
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

// Browser preview only: a modal moves focus to its first control, and the browser then draws
// its own focus ring around it. A phone has no such ring. React Native's types do not list 'none'.
export const noFocusRing: ViewStyle = Platform.OS === 'web' ? ({ outlineStyle: 'none' } as unknown as ViewStyle) : {};

export const styles = StyleSheet.create({
  screen: { flex: 1 },
  header: {
    minHeight: 52,
    paddingHorizontal: spacing.sm,
    paddingTop: spacing.xs,
    flexDirection: 'row',
    alignItems: 'center',
  },
  headerText: { flex: 1, minWidth: 0, paddingHorizontal: spacing.xs },
  iconButton: { alignItems: 'center', justifyContent: 'center', ...noFocusRing },
  button: {
    paddingHorizontal: spacing.xl,
    borderRadius: radius.control,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: spacing.sm,
  },
  buttonSmall: { minHeight: 36, paddingHorizontal: 14, borderRadius: radius.pill },
  buttonSmallQuiet: { minHeight: TOUCH },
  buttonOutline: { borderWidth: HAIRLINE, borderColor: colors.lineStrong, backgroundColor: 'transparent' },
  section: { paddingHorizontal: GUTTER },
  sectionTitle: { paddingHorizontal: GUTTER, marginTop: spacing.xxxl, marginBottom: spacing.xs },
  divider: { height: HAIRLINE, backgroundColor: colors.line },
  avatar: { alignItems: 'center', justifyContent: 'center' },
  chipTarget: { minHeight: TOUCH, justifyContent: 'center' },
  chip: {
    height: 32,
    paddingHorizontal: 13,
    borderRadius: radius.pill,
    borderWidth: HAIRLINE,
    borderColor: colors.lineStrong,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 5,
  },
  row: { minHeight: 56, flexDirection: 'row', alignItems: 'center', gap: spacing.md },
  rowLine: { borderBottomWidth: HAIRLINE, borderBottomColor: colors.line },
  centered: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.huge, gap: spacing.xl },
  centerText: { textAlign: 'center' },
  empty: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.huge, gap: spacing.sm },
  bannerAccent: { backgroundColor: colors.accentTint, paddingVertical: 14, paddingHorizontal: GUTTER, gap: 2 },
  bannerNeutral: {
    marginHorizontal: GUTTER,
    paddingVertical: 14,
    borderTopWidth: HAIRLINE,
    borderBottomWidth: HAIRLINE,
    borderColor: colors.line,
    gap: 2,
  },
  bannerTop: { flexDirection: 'row', alignItems: 'center', gap: spacing.md },
  bannerAction: { flexDirection: 'row', alignItems: 'center', gap: 1 },
  // Underlined field: no box.
  input: {
    minHeight: 48,
    borderBottomWidth: HAIRLINE,
    borderBottomColor: colors.ink,
    paddingHorizontal: 0,
    ...noFocusRing,
    fontFamily: font.regular,
    fontSize: 16,
    letterSpacing: -0.2,
    color: colors.ink,
  },
  backdrop: { flex: 1, justifyContent: 'center', padding: spacing.xxl, backgroundColor: colors.scrim },
  prompt: { backgroundColor: colors.surface, borderRadius: radius.sheet, padding: spacing.xxl, gap: spacing.lg },
  sheetBackdrop: { flex: 1, backgroundColor: colors.scrim, ...noFocusRing },
  sheet: {
    backgroundColor: colors.surface,
    borderTopLeftRadius: radius.sheet,
    borderTopRightRadius: radius.sheet,
    paddingHorizontal: spacing.xxl,
    paddingTop: spacing.md,
    paddingBottom: spacing.lg,
  },
  sheetGrip: {
    alignSelf: 'center',
    width: 36,
    height: 4,
    borderRadius: 2,
    backgroundColor: colors.line,
    marginBottom: spacing.md,
  },
  sheetItem: { minHeight: 52, flexDirection: 'row', alignItems: 'center', gap: spacing.lg },
});
