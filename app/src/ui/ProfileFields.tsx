import { Pressable, Text, TextInput, View } from 'react-native';

import { NICKNAME_MAX_LENGTH, PROFILE_COLORS } from '../constants';
import { styles } from './components';
import { Icon } from './Icon';
import { colors, spacing, type } from './theme';

type Props = {
  nickname: string;
  profileColor: string | null;
  onChangeNickname: (value: string) => void;
  onChangeColor: (value: string) => void;
};

// Nickname and profile color inputs, shared by onboarding and settings.
export function ProfileFields({ nickname, profileColor, onChangeNickname, onChangeColor }: Props) {
  return (
    <View style={{ gap: spacing.xl }}>
      <View style={{ gap: spacing.sm }}>
        <Text style={type.label}>닉네임</Text>
        <TextInput
          accessibilityLabel="닉네임"
          value={nickname}
          onChangeText={onChangeNickname}
          placeholder="친구들이 알아볼 이름"
          placeholderTextColor={colors.grey}
          maxLength={NICKNAME_MAX_LENGTH}
          style={styles.input}
        />
      </View>
      <View style={{ gap: spacing.sm }}>
        <Text style={type.label}>프로필 색</Text>
        <View accessibilityRole="radiogroup" style={{ flexDirection: 'row', flexWrap: 'wrap', gap: spacing.md }}>
          {PROFILE_COLORS.map((color, index) => {
            const selected = color === profileColor;
            return (
              <Pressable
                key={color}
                accessibilityRole="radio"
                accessibilityState={{ selected }}
                accessibilityLabel={`프로필 색 ${index + 1}`}
                onPress={() => onChangeColor(color)}
                style={{
                  width: 48,
                  height: 48,
                  borderRadius: 24,
                  backgroundColor: color,
                  borderWidth: 2,
                  borderColor: selected ? colors.ink : 'transparent',
                  alignItems: 'center',
                  justifyContent: 'center',
                }}>
                {selected && <Icon name="check" size={20} strokeWidth={2.5} />}
              </Pressable>
            );
          })}
        </View>
      </View>
    </View>
  );
}
