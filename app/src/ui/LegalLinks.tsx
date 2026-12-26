import { Linking, Pressable, Text, View } from 'react-native';

import { config } from '../config';
import { spacing, TOUCH, type } from './theme';

// Shown only when the addresses are configured; the documents live outside the site.
export const legalLinks = [
  { title: '개인정보 처리방침', url: config.privacyUrl },
  { title: '이용약관', url: config.termsUrl },
].filter((item): item is { title: string; url: string } => item.url !== null);

export function LegalLinks() {
  if (legalLinks.length === 0) return null;
  return (
    <View style={{ flexDirection: 'row', justifyContent: 'center', gap: spacing.lg }}>
      {legalLinks.map((item) => (
        <Pressable
          key={item.title}
          accessibilityRole="link"
          onPress={() => void Linking.openURL(item.url)}
          style={({ pressed }) => ({ minHeight: TOUCH, minWidth: TOUCH, justifyContent: 'center', opacity: pressed ? 0.5 : 1 })}>
          <Text style={[type.small, { textDecorationLine: 'underline' }]}>{item.title}</Text>
        </Pressable>
      ))}
    </View>
  );
}
