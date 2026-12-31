import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';

import { api, devPlans } from '../../../api';
import { errorMessage, isRoomClosed, isRoomDeleted, serverMessage } from '../../../api/errors';
import type { Plan, PrepaidTier } from '../../../api/types';
import { refundSummary } from '../../../plan/payments';
import { PrepaidFields, validEventDate } from '../../../plan/PrepaidFields';
import { reloadAfterPlanChange } from '../../../plan/reload';
import { usePlans } from '../../../plan/usePlans';
import { comparisonRows, KINDS, kindGains, PLAN_NAMES, VAT_NOTE } from '../../../plan/wording';
import { RoomClosed } from '../../../room/RoomClosed';
import { roomQrPath } from '../../../room/roomScreen';
import { Alert } from '../../../ui/alert';
import { Button, ErrorState, Header, Loading, Screen } from '../../../ui/components';
import { colors, font, GUTTER, HAIRLINE, spacing, type } from '../../../ui/theme';
import { useBack } from '../../../ui/useBack';

const TIERS: PrepaidTier[] = ['small', 'medium', 'large'];

// "방 종류": the three kinds side by side. Only the room's creator changes it, and only a
// free room can change. There is no payment yet: a development build switches the kind
// without one, a production export cannot.
export default function PlanScreen() {
  const params = useLocalSearchParams<{ roomId: string; kind?: string; tier?: string; date?: string; fresh?: string }>();
  const { roomId } = params;
  const router = useRouter();
  const back = useBack(`/rooms/${roomId}`);
  const queryClient = useQueryClient();
  const plans = usePlans();
  const room = useQuery({ queryKey: ['room', roomId], queryFn: () => api.getRoom(roomId) });

  const [picked, setPicked] = useState<Plan | null>(KINDS.find((kind) => kind === params.kind) ?? null);
  const [tier, setTier] = useState<PrepaidTier>(TIERS.find((value) => value === params.tier) ?? 'small');
  const [eventDate, setEventDate] = useState(params.date ?? '');

  // Straight after making the room, inviting comes next.
  const done = () => {
    if (params.fresh) return router.dismissTo(roomQrPath(roomId));
    back();
  };

  const change = useMutation({
    mutationFn: async (kind: Plan) => {
      if (!devPlans) return;
      if (kind === 'prepaid') await devPlans.activatePrepaid(roomId, tier, eventDate);
      else if (kind === 'subscription') await devPlans.startSubscription(roomId);
    },
    onSuccess: () => {
      reloadAfterPlanChange(queryClient);
      done();
    },
    onError: (error) => Alert.alert('방 종류를 바꾸지 못했어요', serverMessage(error)),
  });

  if (isRoomClosed(room.error)) return <RoomClosed roomId={roomId} deleted={isRoomDeleted(room.error)} />;
  if (room.isPending || plans.isPending) return <Loading />;
  if (room.isError || plans.isError) {
    const retry = () => {
      void room.refetch();
      void plans.refetch();
    };
    return <ErrorState message={errorMessage(room.error ?? plans.error)} onRetry={retry} />;
  }

  const { plan: current, createdByMe, canActivatePrepaid, canStartSubscription } = room.data;
  const selected = picked ?? current;
  const allowed =
    selected === 'prepaid' ? canActivatePrepaid : selected === 'subscription' ? canStartSubscription : false;
  const changing = selected !== current && allowed;

  // Why nothing can be changed here, when that is the case.
  const fixed = !createdByMe
    ? '방 종류는 방을 만든 사람이 바꿀 수 있어요.'
    : current === 'prepaid'
      ? '선결제한 방은 다른 종류로 바꿀 수 없어요.'
      : current === 'subscription'
        ? '구독 중인 방이에요. 구독이 끝난 뒤에 바꿀 수 있어요.'
        : null;

  return (
    <Screen>
      <Header title="방 종류" subtitle={room.data.name} backIcon="close" onBack={params.fresh ? done : back} />
      <ScrollView contentContainerStyle={{ paddingBottom: spacing.xxl, gap: spacing.xxl }}>
        <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.sm }}>
          <View accessibilityRole="radiogroup" style={styles.tableRow}>
            <View style={styles.labelCell} />
            {KINDS.map((kind) => {
              const on = kind === selected;
              return (
                <Pressable
                  key={kind}
                  accessibilityRole="radio"
                  aria-checked={on}
                  accessibilityLabel={`${PLAN_NAMES[kind]}${kind === current ? ', 지금' : ''}`}
                  onPress={() => setPicked(kind)}
                  style={[styles.cell, styles.head, on && styles.headOn]}>
                  <Text style={[on ? type.bodyMedium : type.body, { fontSize: 14 }]}>{PLAN_NAMES[kind]}</Text>
                  <Text style={type.small}>{kind === current ? '지금' : ' '}</Text>
                </Pressable>
              );
            })}
          </View>
          {comparisonRows(plans.data).map((row) => (
            <View key={row.label} style={[styles.tableRow, styles.line]}>
              <Text style={[type.small, styles.labelCell, { paddingVertical: spacing.md }]}>{row.label}</Text>
              {KINDS.map((kind) => (
                <Text
                  key={kind}
                  style={[
                    type.caption,
                    styles.cell,
                    { paddingVertical: spacing.md },
                    kind === selected && { color: colors.ink, fontFamily: font.medium },
                  ]}>
                  {row.values[kind]}
                </Text>
              ))}
            </View>
          ))}
          {plans.data.vatIncluded && (
            <Text style={[type.small, { marginTop: spacing.sm, textAlign: 'right' }]}>가격은 {VAT_NOTE}</Text>
          )}
        </View>

        <View style={{ paddingHorizontal: GUTTER, gap: spacing.xs }}>
          {fixed && <Text style={[type.body, { marginBottom: spacing.sm }]}>{fixed}</Text>}
          {kindGains(selected, plans.data).map((line) => (
            <Text key={line} style={type.caption}>
              {line}
            </Text>
          ))}
        </View>

        {changing && selected === 'prepaid' && (
          <View style={{ paddingHorizontal: GUTTER }}>
            <PrepaidFields plans={plans.data} tier={tier} eventDate={eventDate} onTier={setTier} onDate={setEventDate} />
          </View>
        )}

        {createdByMe && (
          <View style={{ paddingHorizontal: GUTTER, gap: spacing.xs, alignItems: 'flex-start' }}>
            <Text style={type.small}>{refundSummary(plans.data)}</Text>
            <Button
              title="결제 내역"
              variant="text"
              size="sm"
              style={{ marginLeft: -spacing.md }}
              onPress={() => router.push('/payments')}
            />
          </View>
        )}
      </ScrollView>

      <View style={styles.footer}>
        {!changing ? (
          <Button title={params.fresh ? '친구 초대하기' : '닫기'} onPress={done} />
        ) : __DEV__ ? (
          // Compiled out of a production export, together with the dev addresses.
          <>
            <Text style={[type.small, { textAlign: 'center' }]}>
              개발 미리보기 스위치예요. 결제 없이 방 종류만 바뀌어요.
            </Text>
            <Button
              title={`${PLAN_NAMES[selected]}으로 바꾸기`}
              disabled={selected === 'prepaid' && !validEventDate(eventDate)}
              loading={change.isPending}
              onPress={() => change.mutate(selected)}
            />
          </>
        ) : (
          <>
            <Button title="결제 준비 중이에요" disabled onPress={() => {}} />
            <Button title={params.fresh ? '친구 초대하기' : '방으로 가기'} variant="outline" onPress={done} />
          </>
        )}
      </View>
    </Screen>
  );
}

const styles = StyleSheet.create({
  tableRow: { flexDirection: 'row', gap: spacing.sm },
  line: { borderBottomWidth: HAIRLINE, borderBottomColor: colors.line },
  labelCell: { width: 32 },
  cell: { flex: 1, minWidth: 0 },
  head: { minHeight: 56, paddingVertical: spacing.sm, borderBottomWidth: HAIRLINE, borderBottomColor: colors.line },
  headOn: { borderBottomWidth: 2, borderBottomColor: colors.ink },
  footer: {
    paddingHorizontal: GUTTER,
    paddingTop: spacing.md,
    paddingBottom: spacing.lg,
    gap: spacing.xs,
    borderTopWidth: HAIRLINE,
    borderTopColor: colors.line,
  },
});
