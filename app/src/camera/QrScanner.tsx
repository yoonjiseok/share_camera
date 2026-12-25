import { Linking, StyleSheet, Text, View } from 'react-native';
import { Camera, isScannedCode, useCameraPermission, useObjectOutput } from 'react-native-vision-camera';

import { Button } from '../ui/components';
import { colors, spacing, type } from '../ui/theme';

// Scans an invite QR with the phone camera. The browser preview uses QrScanner.web.tsx.
export function QrScanner({ onScan }: { onScan: (value: string) => void }) {
  const permission = useCameraPermission();
  const output = useObjectOutput({
    types: ['qr'],
    onObjectsScanned(objects) {
      for (const object of objects) {
        if (isScannedCode(object) && object.value) onScan(object.value);
      }
    },
  });

  if (!permission.hasPermission) {
    return (
      <View style={styles.notice}>
        <Text style={[type.bodyBold, styles.text]}>QR을 찍으려면 카메라 허용이 필요해요</Text>
        <Button
          title={permission.canRequestPermission ? '카메라 허용하기' : '설정에서 허용하기'}
          variant="surface"
          size="md"
          onPress={() =>
            permission.canRequestPermission ? void permission.requestPermission() : void Linking.openSettings()
          }
        />
      </View>
    );
  }
  return <Camera style={StyleSheet.absoluteFill} device="back" outputs={[output]} isActive />;
}

const styles = StyleSheet.create({
  notice: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.xxl, gap: spacing.lg },
  text: { color: colors.nightText, textAlign: 'center' },
});
