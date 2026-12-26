import { useState } from 'react';
import { ScrollView, Text, View } from 'react-native';

import { cleanNickname } from '../auth/nickname';
import { Button, Screen } from './components';
import { NicknameField } from './NicknameField';
import { colors, GUTTER, spacing, type } from './theme';

type Props = {
  currentName: string;
  busy: boolean;
  nicknameError: string | null;
  notice: string | null;
  onChangeName: () => void;
  onSave: (nickname: string) => void;
  onLater: () => void;
};

// Someone who has a session and whose nickname another member of this room already has.
export function SameName({ currentName, busy, nicknameError, notice, onChangeName, onSave, onLater }: Props) {
  const [nickname, setNickname] = useState(currentName);
  const cleaned = cleanNickname(nickname);
  return (
    <Screen>
      <ScrollView
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingTop: spacing.xxxl, paddingBottom: spacing.lg, gap: spacing.xxxl, flexGrow: 1 }}
        keyboardShouldPersistTaps="handled">
        <View style={{ gap: spacing.sm }}>
          <Text accessibilityRole="header" style={type.display}>
            이 방에 같은 이름이 있어요
          </Text>
          <Text style={[type.body, { color: colors.grey }]}>닉네임을 바꾸면 다른 방에서도 이 이름이 돼요.</Text>
        </View>
        <NicknameField
          value={nickname}
          onChange={(value) => {
            setNickname(value);
            onChangeName();
          }}
          error={nicknameError}
          autoFocus
        />
        <View style={{ flex: 1 }} />
        <View style={{ gap: spacing.xs }}>
          {notice && (
            <Text accessibilityLiveRegion="polite" role="alert" style={[type.caption, { textAlign: 'center' }]}>
              {notice}
            </Text>
          )}
          <Button title="저장하고 들어가기" disabled={!cleaned} loading={busy} onPress={() => onSave(cleaned)} />
          <Button title="나중에 할게요" variant="text" size="sm" onPress={onLater} />
        </View>
      </ScrollView>
    </Screen>
  );
}
