import { useRouter } from 'expo-router';
import { useRef, useState } from 'react';
import { Text, View } from 'react-native';

import { QrScanner } from '../camera/QrScanner';
import { inviteCodeFromLink } from '../camera/types';
import { Header, Screen } from '../ui/components';
import { colors, radius, spacing, type } from '../ui/theme';

// "QR 찍고 들어가기": scan a friend's invite QR and continue to the invite screen.
export default function ScanScreen() {
  const router = useRouter();
  const handled = useRef(false);
  const [unknown, setUnknown] = useState(false);

  function onScan(value: string) {
    if (handled.current) return;
    const code = inviteCodeFromLink(value);
    if (!code) {
      setUnknown(true);
      return;
    }
    handled.current = true;
    router.replace(`/i/${code}`);
  }

  return (
    <Screen tone="night">
      <Header dark title="QR 찍고 들어가기" onBack={() => router.back()} />
      <View
        style={{
          flex: 1,
          margin: spacing.md,
          borderRadius: radius.xl,
          overflow: 'hidden',
          backgroundColor: colors.nightPanel,
        }}>
        <QrScanner onScan={onScan} />
      </View>
      <Text
        accessibilityLiveRegion="polite"
        style={[type.caption, { color: colors.nightMuted, textAlign: 'center', padding: spacing.xl }]}>
        {unknown ? '이 앱의 초대 QR이 아니에요. 친구의 초대 QR을 비춰 주세요.' : '친구가 보여 주는 초대 QR을 비춰 주세요.'}
      </Text>
    </Screen>
  );
}
