import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';

import { saveMany } from '../album/save';
import { api } from '../api';
import { errorMessage } from '../api/errors';
import type { Gathering } from '../api/types';
import { gatheringCaption } from '../gathering/label';
import { Button, Chevron, Row, Section, SectionTitle } from '../ui/components';
import { COVER_PHOTO_COUNT, CoverStrip } from '../ui/PhotoThumb';
import { GUTTER, spacing, type } from '../ui/theme';

// The room's finished gatherings. `compact`: folded into one row, for above the open
// gathering's photos, where a list under an endless grid would never be reached.
export function PastGatherings({
  gatherings,
  compact,
}: {
  gatherings: UseQueryResult<{ gatherings: Gathering[] }, unknown>;
  compact?: boolean;
}) {
  const router = useRouter();
  const [open, setOpen] = useState(false);
  const past = (gatherings.data?.gatherings ?? [])
    .filter((gathering) => gathering.status === 'closed')
    // Newest first.
    .sort((a, b) => b.number - a.number);

  if (compact) {
    if (past.length === 0) return null;
    return (
      <View style={{ paddingBottom: open ? spacing.xl : 0 }}>
        <Section>
          <Pressable
            accessibilityRole="button"
            aria-expanded={open}
            onPress={() => setOpen(!open)}
            style={({ pressed }) => pressed && { opacity: 0.5 }}>
            <Row last>
              <Text style={[type.body, { flex: 1 }]}>지난 모임 {past.length}개</Text>
              {open ? <Text style={type.caption}>접기</Text> : <Chevron />}
            </Row>
          </Pressable>
        </Section>
        {open && <Entries past={past} onOpen={(id) => router.push(`/gatherings/${id}`)} />}
      </View>
    );
  }

  return (
    <View>
      <SectionTitle>지난 모임</SectionTitle>
      {gatherings.isPending ? (
        <Section>
          <Text style={[type.caption, styles.note]}>불러오는 중이에요…</Text>
        </Section>
      ) : gatherings.isError ? (
        <Section style={{ gap: spacing.md, alignItems: 'flex-start' }}>
          <Text style={[type.caption, styles.note]}>{errorMessage(gatherings.error)}</Text>
          <Button title="다시 시도" variant="outline" size="sm" onPress={() => void gatherings.refetch()} />
        </Section>
      ) : past.length === 0 ? (
        <Section>
          <Text style={[type.caption, styles.note]}>아직 끝난 모임이 없어요. 모임이 끝나면 여기에 앨범이 쌓여요.</Text>
        </Section>
      ) : (
        <Entries past={past} onOpen={(id) => router.push(`/gatherings/${id}`)} />
      )}
    </View>
  );
}

function Entries({ past, onOpen }: { past: Gathering[]; onOpen: (id: string) => void }) {
  return (
    <View style={{ gap: spacing.xxl, marginTop: spacing.sm }}>
      {past.map((gathering) => (
        <GatheringEntry key={gathering.id} gathering={gathering} onPress={() => onOpen(gathering.id)} />
      ))}
    </View>
  );
}

function GatheringEntry({ gathering, onPress }: { gathering: Gathering; onPress: () => void }) {
  const total = gathering.photoCount;
  const cover = useQuery({
    queryKey: ['photos', gathering.id, 'cover'],
    queryFn: () => api.listPhotos(gathering.id, { limit: COVER_PHOTO_COUNT }),
    enabled: total > 0,
  });
  const photos = cover.data?.photos ?? [];
  const label = gatheringCaption(gathering);

  // Each gathering is its own album: its photos, its name, then which gathering of the room
  // it was and when. The save button sits beside the text, outside the pressable album.
  return (
    <View>
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={`${gathering.name}, ${label}, 사진 ${total}장`}
        onPress={onPress}
        style={({ pressed }) => ({ gap: spacing.sm, opacity: pressed ? 0.7 : 1 })}>
        <CoverStrip photos={photos} total={total} />
        <View style={[styles.entryText, total > 0 && { paddingRight: GUTTER + SAVE_WIDTH + spacing.md }]}>
          <Text numberOfLines={1} style={type.bodyMedium}>
            {gathering.name}
          </Text>
          <Text numberOfLines={1} style={type.caption}>
            {label} · {total > 0 ? `${total}장` : '사진 없음'}
          </Text>
        </View>
      </Pressable>
      {total > 0 && (
        <Button
          title="전체 저장"
          label={`${gathering.name} ${label} 전체 저장`}
          icon="download"
          variant="outline"
          size="sm"
          style={styles.entrySave}
          onPress={() => saveMany({ gatheringId: gathering.id })}
        />
      )}
    </View>
  );
}

// Width kept free beside an entry's text for its save button.
const SAVE_WIDTH = 118;

const styles = StyleSheet.create({
  note: { paddingVertical: spacing.sm },
  entryText: { paddingHorizontal: GUTTER, minHeight: 44, justifyContent: 'center' },
  // Centred on the two text lines under the photo strip.
  entrySave: { position: 'absolute', right: GUTTER, bottom: 4, width: SAVE_WIDTH },
});
