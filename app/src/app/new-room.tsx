import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, Text, TextInput, View } from 'react-native';

import { api } from '../api';
import { ApiError, errorMessage } from '../api/errors';
import type { Plan, PrepaidTier } from '../api/types';
import { startKakaoLogin } from '../auth/kakao';
import { ROOM_NAME_MAX_LENGTH } from '../constants';
import { ChoiceRow } from '../plan/ChoiceRow';
import { PrepaidFields, validEventDate } from '../plan/PrepaidFields';
import { usePlans } from '../plan/usePlans';
import { KIND_TITLES, kindPrice, kindSummary } from '../plan/wording';
import { roomQrPath } from '../room/roomScreen';
import { Alert } from '../ui/alert';
import { Button, Header, Screen, styles } from '../ui/components';
import { colors, GUTTER, spacing, type } from '../ui/theme';
import { useBack } from '../ui/useBack';

const ORDER: Plan[] = ['prepaid', 'subscription', 'free'];

// A name, then what kind of room. The room is always made free first; another kind is then
// applied on the plan step, where payment will be.
export default function NewRoomScreen() {
  const router = useRouter();
  const back = useBack('/');
  const queryClient = useQueryClient();
  const plans = usePlans();
  const [name, setName] = useState('');
  const [kind, setKind] = useState<Plan>('free');
  const [tier, setTier] = useState<PrepaidTier>('small');
  const [eventDate, setEventDate] = useState('');

  const create = useMutation({
    mutationFn: api.createRoom,
    onSuccess: (room) => {
      void queryClient.invalidateQueries({ queryKey: ['rooms'] });
      // A new room opens on its QR code: inviting comes first.
      router.replace(roomQrPath(room.id));
      if (kind === 'free') return;
      const prepaid = kind === 'prepaid' ? `&tier=${tier}&date=${eventDate}` : '';
      router.push(`/rooms/${room.id}/plan?kind=${kind}${prepaid}&fresh=1`);
    },
    onError: (error) => {
      if (error instanceof ApiError && error.code === 'KAKAO_REQUIRED') return startKakaoLogin('createRoom');
      Alert.alert('방을 만들지 못했어요', errorMessage(error));
    },
  });

  const trimmed = name.trim();
  const ready = trimmed !== '' && (kind !== 'prepaid' || validEventDate(eventDate));
  const submit = () => ready && !create.isPending && create.mutate(trimmed);

  return (
    <Screen>
      <Header title="새 방 만들기" backIcon="close" onBack={back} />
      <ScrollView
        contentContainerStyle={{ paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.xxl, gap: spacing.xxxl }}
        keyboardShouldPersistTaps="handled">
        <View style={{ gap: spacing.xs }}>
          <Text style={type.label}>방 이름</Text>
          <TextInput
            accessibilityLabel="방 이름"
            value={name}
            onChangeText={setName}
            placeholder="모임이나 행사의 이름"
            placeholderTextColor={colors.placeholder}
            maxLength={ROOM_NAME_MAX_LENGTH}
            onSubmitEditing={submit}
            style={styles.input}
          />
        </View>
        <View accessibilityRole="radiogroup">
          <Text style={type.label}>어떤 방인가요?</Text>
          {ORDER.map((option) => (
            <ChoiceRow
              key={option}
              title={KIND_TITLES[option]}
              price={plans.data ? kindPrice(option, plans.data) : undefined}
              detail={plans.data ? kindSummary(option, plans.data) : undefined}
              selected={kind === option}
              onPress={() => setKind(option)}
            />
          ))}
        </View>
        {kind === 'prepaid' && plans.data && (
          <PrepaidFields plans={plans.data} tier={tier} eventDate={eventDate} onTier={setTier} onDate={setEventDate} />
        )}
      </ScrollView>
      <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.lg, gap: spacing.xs }}>
        {kind !== 'free' && (
          <Text style={[type.small, { textAlign: 'center' }]}>방을 만든 다음 화면에서 방 종류를 바꿔요.</Text>
        )}
        <Button title="만들기" disabled={!ready} loading={create.isPending} onPress={submit} />
      </View>
    </Screen>
  );
}
