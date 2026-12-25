import { Pressable, Text, TextInput, View } from 'react-native';

import { NICKNAME_MAX_LENGTH, PROFILE_COLORS } from '../constants';
import { styles } from './components';
import { colors, spacing } from './theme';

type Props = {
  nickname: string;
  profileColor: string | null;
  onChangeNickname: (value: string) => void;
  onChangeColor: (value: string) => void;
};

// Nickname and profile color inputs, shared by onboarding and settings.
export function ProfileFields({ nickname, profileColor, onChangeNickname, onChangeColor }: Props) {
  return (
    <View style={{ gap: spacing.md }}>
      <View style={{ gap: spacing.sm }}>
        <Text style={styles.sectionTitle}>닉네임</Text>
        <TextInput
          value={nickname}
          onChangeText={onChangeNickname}
          placeholder="친구들이 알아볼 이름"
          placeholderTextColor={colors.textMuted}
          maxLength={NICKNAME_MAX_LENGTH}
          style={styles.input}
        />
      </View>
      <View style={{ gap: spacing.sm }}>
        <Text style={styles.sectionTitle}>프로필 색</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing.md }}>
          {PROFILE_COLORS.map((color) => {
            const selected = color === profileColor;
            return (
              <Pressable
                key={color}
                accessibilityRole="radio"
                accessibilityState={{ selected }}
                accessibilityLabel={`프로필 색 ${color}`}
                onPress={() => onChangeColor(color)}
                style={{
                  width: 48,
                  height: 48,
                  borderRadius: 24,
                  backgroundColor: color,
                  borderWidth: 3,
                  borderColor: selected ? colors.text : 'transparent',
                }}
              />
            );
          })}
        </View>
      </View>
    </View>
  );
}
