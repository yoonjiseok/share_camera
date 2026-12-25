import { useQuery } from '@tanstack/react-query';
import { Image } from 'expo-image';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useState } from 'react';
import { ActivityIndicator, FlatList, Linking, Pressable, StyleSheet, Text, View } from 'react-native';

import { api } from '../../../api';
import { errorMessage } from '../../../api/errors';
import type { Candidate } from '../../../importing/candidates';
import { importAvailability } from '../../../importing/deadline';
import { importMode, loadCandidates, toUploadFile } from '../../../importing/source';
import { Alert } from '../../../ui/alert';
import { Button, EmptyState, ErrorState, Header, Loading, Screen } from '../../../ui/components';
import { formatDateTime, formatTime } from '../../../ui/format';
import { Icon } from '../../../ui/Icon';
import { colors, font, GUTTER, HAIRLINE, PHOTO_GAP, spacing, tints, type } from '../../../ui/theme';
import { uploadQueue } from '../../../upload';

const COLUMNS = 3;
const GAP = PHOTO_GAP;

type Step =
  | { name: 'intro' }
  | { name: 'finding' }
  | { name: 'denied' }
  | { name: 'confirm'; candidates: Candidate[] }
  | { name: 'sending'; done: number; total: number };

// "모임 사진 가져오기": photos taken with the phone's own camera during the gathering.
// Nothing is uploaded before the user has seen the list and confirmed it.
export default function ImportScreen() {
  const { gatheringId } = useLocalSearchParams<{ gatheringId: string }>();
  const router = useRouter();
  const [step, setStep] = useState<Step>({ name: 'intro' });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [gridWidth, setGridWidth] = useState(0);

  const gathering = useQuery({
    queryKey: ['gathering', gatheringId],
    queryFn: () => api.getGathering(gatheringId),
  });

  if (gathering.isPending) return <Loading />;
  if (gathering.isError) {
    return <ErrorState message={errorMessage(gathering.error)} onRetry={() => void gathering.refetch()} />;
  }
  const detail = gathering.data;
  const toAlbum = () => router.replace(`/gatherings/${detail.id}`);

  // The server stops accepting imports at the deadline; say so instead of letting them fail.
  if (importAvailability(detail) === 'ended' && step.name !== 'sending') {
    return (
      <Screen>
        <Header title="모임 사진 가져오기" subtitle={detail.name} onBack={() => router.back()} backIcon="close" />
        <EmptyState
          title="가져오기 기간이 끝났어요"
          message={
            detail.importDeadline
              ? `이 모임의 사진은 ${formatDateTime(detail.importDeadline)}까지 가져올 수 있었어요.`
              : undefined
          }>
          <Button title="앨범으로" variant="outline" size="md" style={{ marginTop: spacing.xl }} onPress={toAlbum} />
        </EmptyState>
      </Screen>
    );
  }

  async function find() {
    setStep({ name: 'finding' });
    try {
      const result = await loadCandidates({
        from: new Date(detail.startedAt),
        to: detail.endedAt ? new Date(detail.endedAt) : new Date(),
      });
      if (result.status === 'denied') return setStep({ name: 'denied' });
      if (result.status === 'cancelled') return setStep({ name: 'intro' });
      // Photos taken outside the gathering start unselected: nothing private goes up by accident.
      setSelected(new Set(result.candidates.filter((item) => item.inWindow).map((item) => item.key)));
      setStep({ name: 'confirm', candidates: result.candidates });
    } catch {
      setStep({ name: 'intro' });
      Alert.alert('사진을 불러오지 못했어요', '잠시 뒤 다시 시도해 주세요.');
    }
  }

  async function send(candidates: Candidate[]) {
    const chosen = candidates.filter((item) => selected.has(item.key));
    let skipped = 0;
    for (const [index, candidate] of chosen.entries()) {
      setStep({ name: 'sending', done: index, total: chosen.length });
      try {
        // Location is removed here, on the device, before the file can be queued.
        const file = await toUploadFile(candidate);
        await uploadQueue.enqueue({
          gatheringId: detail.id,
          source: 'import',
          originalUri: file.uri,
          mimeType: file.mimeType,
          takenAt: candidate.takenAt ?? new Date().toISOString(),
        });
      } catch {
        skipped += 1;
      }
    }
    if (skipped > 0) {
      Alert.alert(
        `${skipped}장은 올리지 않았어요`,
        '위치 정보를 지울 수 없거나 파일을 읽지 못한 사진이에요. 나머지는 올리고 있어요.',
      );
    }
    toAlbum();
  }

  const toggle = (key: string) =>
    setSelected((current) => {
      const next = new Set(current);
      if (!next.delete(key)) next.add(key);
      return next;
    });

  const tileSize = gridWidth > 0 ? (gridWidth - GAP * (COLUMNS - 1)) / COLUMNS : 0;

  return (
    <Screen>
      <Header title="모임 사진 가져오기" subtitle={detail.name} onBack={() => router.back()} backIcon="close" />

      {step.name === 'intro' && (
        <>
          <View style={styles.intro}>
            <View style={{ gap: spacing.sm }}>
              <Text accessibilityRole="header" style={type.display}>
                기본 카메라로 찍은 사진도{'\n'}함께 모아요
              </Text>
              <Text style={[type.body, { color: colors.grey }]}>
                {importMode === 'scan'
                  ? '모임 시간에 찍은 사진을 찾아서 보여 드려요.\n뺄 사진만 빼고 한 번에 올릴 수 있어요.'
                  : '모임에서 찍은 사진을 골라 주세요.\n올리기 전에 한 번 더 확인할 수 있어요.'}
              </Text>
            </View>
            <View>
              {[
                '이미 올린 사진은 다시 올라가지 않아요',
                '위치 정보는 올리기 전에 지워요',
                '확인한 사진만 올라가요',
                ...(detail.importDeadline ? [`${formatDateTime(detail.importDeadline)}까지 가져올 수 있어요`] : []),
              ].map((line) => (
                <View key={line} style={styles.point}>
                  <Icon name="check" size={16} color={colors.grey} />
                  <Text style={[type.body, { fontSize: 14, flex: 1 }]}>{line}</Text>
                </View>
              ))}
            </View>
          </View>
          <View style={styles.footer}>
            <Button title={importMode === 'scan' ? '모임 사진 찾기' : '사진 고르기'} onPress={() => void find()} />
            <Button title="나중에 할게요" variant="text" size="sm" onPress={toAlbum} />
          </View>
        </>
      )}

      {step.name === 'finding' && <Loading />}

      {step.name === 'denied' && (
        <EmptyState
          title="사진을 볼 수 없어요"
          message={'모임 사진을 찾으려면 사진 접근을 허용해 주세요.\n고른 사진만 볼 수 있게 허용해도 돼요.'}>
          <Button
            title="설정에서 허용하기"
            variant="outline"
            size="md"
            style={{ marginTop: spacing.xl }}
            onPress={() => void Linking.openSettings()}
          />
          <Button title="다시 시도" variant="text" size="sm" onPress={() => void find()} />
        </EmptyState>
      )}

      {step.name === 'sending' && (
        <View accessibilityLiveRegion="polite" style={styles.center}>
          <ActivityIndicator size="small" color={colors.grey} />
          <Text style={type.body}>
            올릴 준비를 하고 있어요 {step.done} / {step.total}
          </Text>
        </View>
      )}

      {step.name === 'confirm' &&
        (step.candidates.length === 0 ? (
          <EmptyState title="모임 시간에 찍은 사진이 없어요" message="기본 카메라로 찍은 사진을 찾지 못했어요.">
            <Button title="앨범으로" variant="outline" size="md" style={{ marginTop: spacing.xl }} onPress={toAlbum} />
          </EmptyState>
        ) : (
          <>
            <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.sm, paddingBottom: spacing.lg, gap: 2 }}>
              <Text accessibilityRole="header" style={type.title}>
                {selected.size}장을 올릴까요?
              </Text>
              <Text style={type.caption}>올리지 않을 사진은 눌러서 빼 주세요.</Text>
            </View>
            <View style={{ flex: 1 }} onLayout={(event) => setGridWidth(event.nativeEvent.layout.width)}>
              {tileSize > 0 && (
                <FlatList
                  data={step.candidates}
                  numColumns={COLUMNS}
                  keyExtractor={(item) => item.key}
                  columnWrapperStyle={{ gap: GAP }}
                  contentContainerStyle={{ gap: GAP, paddingBottom: spacing.lg }}
                  renderItem={({ item, index }) => {
                    const on = selected.has(item.key);
                    return (
                      <Pressable
                        accessibilityRole="checkbox"
                        accessibilityState={{ checked: on }}
                        accessibilityLabel={`사진${item.takenAt ? `, ${formatTime(item.takenAt)}` : ''}${item.inWindow ? '' : ', 모임 시간 밖'}`}
                        onPress={() => toggle(item.key)}
                        style={{
                          width: tileSize,
                          height: tileSize,
                          overflow: 'hidden',
                          backgroundColor: tints[index % tints.length],
                        }}>
                        <Image
                          source={{ uri: item.previewUri }}
                          contentFit="cover"
                          style={[StyleSheet.absoluteFill, !on && { opacity: 0.35 }]}
                        />
                        {!item.inWindow && (
                          <View style={styles.outside}>
                            <Text style={{ fontFamily: font.medium, fontSize: 11, lineHeight: 16, color: colors.nightText }}>모임 시간 밖</Text>
                          </View>
                        )}
                        <View style={[styles.check, on && { backgroundColor: colors.ink, borderColor: colors.ink }]}>
                          {on && <Icon name="check" size={13} color={colors.surface} strokeWidth={2} />}
                        </View>
                      </Pressable>
                    );
                  }}
                />
              )}
            </View>
            <View style={styles.footer}>
              <Button
                title={`${selected.size}장 올리기`}
                disabled={selected.size === 0}
                onPress={() => void send(step.candidates)}
              />
            </View>
          </>
        ))}
    </Screen>
  );
}

const styles = StyleSheet.create({
  intro: { flex: 1, paddingHorizontal: GUTTER, paddingTop: spacing.xxxl, gap: spacing.xxxl },
  point: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.md,
    borderBottomWidth: HAIRLINE,
    borderBottomColor: colors.line,
  },
  footer: { paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.lg, gap: spacing.xs },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center', gap: spacing.md },
  check: {
    position: 'absolute',
    top: 6,
    right: 6,
    width: 22,
    height: 22,
    borderRadius: 11,
    borderWidth: 1.5,
    borderColor: colors.nightText,
    backgroundColor: 'rgba(11, 11, 13, 0.18)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  outside: {
    position: 'absolute',
    left: 6,
    bottom: 6,
    height: 20,
    justifyContent: 'center',
    backgroundColor: colors.nightVeil,
    borderRadius: 10,
    paddingHorizontal: 7,
  },
});
