import { useQuery } from '@tanstack/react-query';
import { useIsFocused, useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import {
  ActivityIndicator,
  type NativeSyntheticEvent,
  ScrollView,
  StyleSheet,
  Text,
  type TextStyle,
  useWindowDimensions,
  View,
  type ViewStyle,
} from 'react-native';
import QRCode from 'react-native-qrcode-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { api } from '../../../api';
import { ApiError, errorMessage, isRoomClosed, isRoomDeleted, serverMessage } from '../../../api/errors';
import { INVITE_REFRESH_MS } from '../../../constants';
import { controlsDimmed, QR_CONTROLS, QR_PAD, qrLayout, quietZone, shortLink } from '../../../room/qrDisplay';
import { QR_INSTRUCTION, QrPrintSheet } from '../../../room/QrPrintSheet';
import { RoomClosed } from '../../../room/RoomClosed';
import { roomQrPath } from '../../../room/roomScreen';
import { useFullscreen, useIdle, useScreenAwake } from '../../../room/useQrDisplay';
import { Button, ErrorState, Loading, Screen } from '../../../ui/components';
import { formatDate } from '../../../ui/format';
import { colors, font, spacing } from '../../../ui/theme';

// "QR 띄우기": the room's code as large as the window allows, to hold up, put on a table,
// project or print. It never makes a new link.
export default function RoomQrScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  const router = useRouter();
  const focused = useIsFocused();
  const viewport = useWindowDimensions();
  const insets = useSafeAreaInsets();

  // Left up all day: the link is asked for again now and then, and when the page comes back.
  const refresh = {
    refetchInterval: (query: { state: { error: unknown } }) =>
      focused && !isRoomClosed(query.state.error) ? INVITE_REFRESH_MS : false,
    refetchOnWindowFocus: 'always',
  } as const;
  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId), ...refresh });
  const invite = useQuery({ queryKey: ['invite', roomId], queryFn: () => api.getCurrentInvite(roomId), ...refresh });

  useScreenAwake(focused);

  const errors = [room.error, invite.error];
  if (errors.some(isRoomClosed)) return <RoomClosed roomId={roomId} deleted={errors.some(isRoomDeleted)} />;

  const close = () => router.dismissTo(roomQrPath(roomId));
  if (!room.data) {
    if (!room.isError) return <Loading />;
    return <ErrorState message={errorMessage(room.error)} onRetry={() => void room.refetch()} />;
  }

  // A reload that fails on a weak connection keeps the code up; a link the server says is
  // dead does not stay.
  const dead = invite.error instanceof ApiError && invite.error.code === 'INVITE_INVALID';
  const shown = dead ? undefined : invite.data;

  if (!shown && invite.isError) {
    return (
      <Screen>
        <ErrorState message={serverMessage(invite.error)} onRetry={() => void invite.refetch()} />
        <Controls onClose={close} printable={false} />
      </Screen>
    );
  }

  const { name } = room.data;
  const { side, row, scale } = qrLayout(
    viewport.width - insets.left - insets.right,
    viewport.height - insets.top - insets.bottom,
  );
  const sized = (fontSize: number): TextStyle => ({
    fontSize: Math.round(fontSize * scale),
    lineHeight: Math.round(fontSize * scale * 1.4),
    textAlign: 'center',
  });

  const title = (
    <Text accessibilityRole="header" numberOfLines={2} style={[styles.name, sized(28)]}>
      {name}
    </Text>
  );
  const code = (
    <View
      accessibilityRole="image"
      accessibilityLabel="초대 QR 코드"
      style={{ width: side, height: side, alignItems: 'center', justifyContent: 'center' }}>
      {shown ? (
        <QRCode
          value={shown.url}
          size={side}
          quietZone={quietZone(side)}
          color={colors.ink}
          backgroundColor={colors.surface}
        />
      ) : (
        <ActivityIndicator accessibilityLabel="불러오는 중" color={colors.grey} />
      )}
    </View>
  );
  const text = (
    <>
      <Text style={[styles.line, sized(17)]}>{QR_INSTRUCTION}</Text>
      {shown && (
        <View>
          <Text selectable style={[styles.small, sized(14)]}>
            {shortLink(shown.url)}
          </Text>
          {shown.expiresAt ? (
            <Text style={[styles.small, sized(13)]}>{formatDate(shown.expiresAt)}까지 쓸 수 있어요</Text>
          ) : null}
        </View>
      )}
    </>
  );

  return (
    <Screen>
      <ScrollView contentContainerStyle={[styles.page, row && styles.pageRow]}>
        {row ? (
          <>
            {code}
            <View style={styles.column}>
              {title}
              {text}
            </View>
          </>
        ) : (
          <>
            {title}
            {code}
            {text}
          </>
        )}
      </ScrollView>
      <Controls onClose={close} printable={!!shown} />
      {focused && shown && <QrPrintSheet
          name={name}
          url={shown.url}
          until={shown.expiresAt ? formatDate(shown.expiresAt) : undefined}
        />}
    </Screen>
  );
}

// Top right corner; fades while nobody is using the page.
function Controls({ onClose, printable }: { onClose: () => void; printable: boolean }) {
  const idle = useIdle();
  const fullscreen = useFullscreen();
  const [focused, setFocused] = useState(false);
  const insets = useSafeAreaInsets();
  const still = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  return (
    <View
      // Keyboard focus only: a clicked button would otherwise hold the controls up.
      onFocus={(event: NativeSyntheticEvent<unknown>) =>
        setFocused((event.target as unknown as Element).matches(':focus-visible'))
      }
      onBlur={() => setFocused(false)}
      style={[
        styles.controls,
        { top: insets.top + spacing.xs, right: insets.right + spacing.sm },
        { opacity: controlsDimmed({ idle, focused }) ? 0.2 : 1 },
        !still && fade,
      ]}>
      <Button title="닫기" variant="outline" size="sm" onPress={onClose} />
      {fullscreen.supported && (
        <Button
          title={fullscreen.active ? '전체 화면 끝내기' : '전체 화면'}
          variant="outline"
          size="sm"
          onPress={fullscreen.toggle}
        />
      )}
      {printable && <Button title="인쇄" variant="outline" size="sm" onPress={() => window.print()} />}
    </View>
  );
}

// Web-only style properties, which React Native's types do not list.
const fade = { transitionProperty: 'opacity', transitionDuration: '300ms' } as unknown as ViewStyle;

const styles = StyleSheet.create({
  page: {
    flexGrow: 1,
    alignItems: 'center',
    justifyContent: 'center',
    gap: spacing.sm,
    paddingHorizontal: QR_PAD,
    paddingTop: QR_CONTROLS,
    paddingBottom: QR_PAD,
  },
  pageRow: { flexDirection: 'row', gap: QR_PAD },
  column: { flex: 1, minWidth: 0, gap: spacing.lg },
  name: { fontFamily: font.medium, color: colors.ink, letterSpacing: -0.5 },
  line: { fontFamily: font.regular, color: colors.ink, letterSpacing: -0.3 },
  small: { fontFamily: font.regular, color: colors.grey },
  controls: { position: 'absolute', flexDirection: 'row', gap: spacing.sm },
});
