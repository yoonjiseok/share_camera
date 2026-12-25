import { useState } from 'react';
import { StyleSheet, Text, TextInput, View } from 'react-native';

import { Button, styles as shared } from '../ui/components';
import { colors, spacing, type } from '../ui/theme';

// Browser preview only: paste the invite link instead of scanning the QR.
export function QrScanner({ onScan }: { onScan: (value: string) => void }) {
  const [link, setLink] = useState('');
  return (
    <View style={styles.box}>
      <Text style={[type.bodyBold, styles.text]}>미리보기: 초대 링크를 붙여 넣어 주세요</Text>
      <TextInput
        accessibilityLabel="초대 링크"
        value={link}
        onChangeText={setLink}
        placeholder="https://…/i/…"
        placeholderTextColor={colors.grey}
        autoCapitalize="none"
        onSubmitEditing={() => onScan(link)}
        style={[shared.input, { alignSelf: 'stretch' }]}
      />
      <Button title="들어가기" variant="surface" size="md" disabled={!link.trim()} onPress={() => onScan(link)} />
    </View>
  );
}

const styles = StyleSheet.create({
  box: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: spacing.xxl, gap: spacing.lg },
  text: { color: colors.nightText, textAlign: 'center' },
});
