import { useState } from 'react';
import { Modal, Text, View } from 'react-native';

import { serverMessage } from '../api/errors';
import { useAuth } from '../auth/AuthContext';
import { PIN_LENGTH, pinProblem } from '../auth/pin';
import { Button, styles } from './components';
import { PinField } from './PinField';
import { useBackToClose } from './useBackToClose';
import { spacing, type } from './theme';

// Sets or changes the password.
export function PinPrompt({ visible, onClose }: { visible: boolean; onClose: () => void }) {
  useBackToClose(visible, onClose);
  return (
    <Modal visible={visible} transparent animationType="fade" onRequestClose={onClose}>
      {/* Mounted only while open, so what was typed is gone once it closes. */}
      {visible && <Body onClose={onClose} />}
    </Modal>
  );
}

function Body({ onClose }: { onClose: () => void }) {
  const { state, setPin } = useAuth();
  const changing = state.status === 'signedIn' && state.user.hasPin;
  const [title] = useState(changing ? '비밀번호 바꾸기' : '비밀번호 정하기');
  const [pin, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);

  async function submit() {
    if (pin.length < PIN_LENGTH || busy) return;
    const problem = pinProblem(pin);
    if (problem) return setFailure(problem);
    setBusy(true);
    setFailure(null);
    try {
      await setPin(pin);
      onClose();
    } catch (error) {
      setFailure(serverMessage(error));
      setBusy(false);
    }
  }

  return (
    <View style={styles.backdrop}>
      <View style={styles.prompt}>
        <View style={{ gap: spacing.xs }}>
          <Text style={type.heading}>{title}</Text>
          <Text style={type.caption}>
            다른 기기에서 이어서 쓸 때 필요해요.
            {changing ? ' 바꾸면 다른 기기에서는 로그아웃돼요.' : ''}
          </Text>
        </View>
        <PinField
          autoFocus
          label="새 비밀번호 6자리"
          placeholder="숫자 6자리"
          value={pin}
          onChange={(value) => {
            setValue(value);
            setFailure(null);
          }}
          onSubmit={() => void submit()}
        />
        {failure && (
          <Text role="alert" accessibilityLiveRegion="polite" style={type.caption}>
            {failure}
          </Text>
        )}
        <View style={{ flexDirection: 'row', gap: spacing.sm, marginTop: spacing.sm }}>
          <Button title="취소" variant="outline" size="md" onPress={onClose} style={{ flex: 1 }} />
          <Button
            title="저장"
            size="md"
            onPress={() => void submit()}
            disabled={pin.length < PIN_LENGTH}
            loading={busy}
            style={{ flex: 1 }}
          />
        </View>
      </View>
    </View>
  );
}
