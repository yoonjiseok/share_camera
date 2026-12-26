import { Pressable, Text, View } from 'react-native';

import { PROFILE_COLORS } from '../constants';
import { NicknameField } from './NicknameField';
import { colors, spacing, type } from './theme';

type Props = {
  nickname: string;
  profileColor: string | null;
  onChangeNickname: (value: string) => void;
  onChangeColor: (value: string) => void;
  // Why the server refused the nickname.
  nicknameError?: string | null;
};

// Nickname and profile color inputs, shared by onboarding and settings.
export function ProfileFields({ nickname, profileColor, onChangeNickname, onChangeColor, nicknameError }: Props) {
  return (
    <View style={{ gap: spacing.xxl }}>
      <NicknameField value={nickname} onChange={onChangeNickname} error={nicknameError} />
      <View style={{ gap: spacing.sm }}>
        <Text style={type.label}>프로필 색</Text>
        <View accessibilityRole="radiogroup" style={{ flexDirection: 'row', flexWrap: 'wrap', marginHorizontal: -5 }}>
          {PROFILE_COLORS.map((color, index) => {
            const selected = color === profileColor;
            return (
              <Pressable
                key={color}
                accessibilityRole="radio"
                accessibilityState={{ selected }}
                accessibilityLabel={`프로필 색 ${index + 1}`}
                onPress={() => onChangeColor(color)}
                // Eight to a row: each cell is an eighth of the width and a full touch target tall.
                style={{ width: '12.5%', height: 48, alignItems: 'center', justifyContent: 'center' }}>
                {/* The swatch sits inside a ring that shows only when it is chosen. */}
                <View
                  style={{
                    width: 40,
                    height: 40,
                    borderRadius: 20,
                    borderWidth: 1,
                    borderColor: selected ? colors.ink : 'transparent',
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}>
                  <View style={{ width: 30, height: 30, borderRadius: 15, backgroundColor: color }} />
                </View>
              </Pressable>
            );
          })}
        </View>
      </View>
    </View>
  );
}
