import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Text, TextInput, View } from 'react-native';

import { inviteCodeFromLink } from '../invite/link';
import { Button, Header, Screen, styles } from '../ui/components';
import { colors, GUTTER, spacing, type } from '../ui/theme';
import { useBack } from '../ui/useBack';

// "초대 링크로 들어가기": paste a friend's invite link. A QR is scanned with the phone's own
// camera, which opens the link by itself.
export default function InviteLinkScreen() {
  const router = useRouter();
  const back = useBack('/');
  const [link, setLink] = useState('');
  const [unknown, setUnknown] = useState(false);

  function enter() {
    const code = inviteCodeFromLink(link);
    if (code) router.replace(`/i/${code}`);
    else setUnknown(true);
  }

  return (
    <Screen>
      <Header title="초대 링크로 들어가기" onBack={back} />
      <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.xxl, gap: spacing.lg }}>
        <Text style={type.caption}>
          초대 QR은 휴대폰 기본 카메라로 찍으면 바로 열려요. 링크나 코드를 받았다면 여기에 붙여 넣어 주세요.
        </Text>
        <TextInput
          accessibilityLabel="초대 링크"
          value={link}
          onChangeText={(value) => {
            setLink(value);
            setUnknown(false);
          }}
          placeholder="https://…/i/…"
          placeholderTextColor={colors.placeholder}
          autoCapitalize="none"
          autoCorrect={false}
          onSubmitEditing={enter}
          style={styles.input}
        />
        {unknown && (
          <Text accessibilityLiveRegion="polite" style={type.caption}>
            초대 링크가 아니에요. 친구에게 받은 링크를 그대로 붙여 넣어 주세요.
          </Text>
        )}
        <Button title="들어가기" disabled={!link.trim()} onPress={enter} />
      </View>
    </Screen>
  );
}
