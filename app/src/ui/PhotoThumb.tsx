import { Image } from 'expo-image';
import type { ReactNode } from 'react';
import { StyleSheet, Text, View, type StyleProp, type ViewStyle } from 'react-native';

import { isViewable } from '../album/limit';
import { forgetUrl, stableUrl } from '../album/stableUrl';
import type { Photo } from '../api/types';
import { formatDuration } from './format';
import { Icon } from './Icon';
import { colors, font, PHOTO_GAP, tints } from './theme';

type Props = {
  // Null: nothing to show yet (placeholder tint only).
  photoId: string | null;
  thumbUrl: string | null;
  // Position in the grid; picks the placeholder tint.
  index: number;
  label?: string;
  children?: ReactNode;
  // The caller sizes the tile: an explicit width and height, or flex inside a row.
  style?: StyleProp<ViewStyle>;
};

// A photo tile. Shows a soft tint until the thumbnail has loaded.
export function PhotoThumb({ photoId, thumbUrl, index, label, children, style }: Props) {
  const key = `${photoId}:thumb`;
  return (
    <View style={[styles.tile, { backgroundColor: tints[index % tints.length] }, style]}>
      {photoId && thumbUrl && (
        <Image
          accessibilityLabel={label}
          source={{ uri: stableUrl(key, thumbUrl), cacheKey: key }}
          contentFit="cover"
          transition={120}
          onError={() => forgetUrl(key)}
          style={StyleSheet.absoluteFill}
        />
      )}
      {children}
    </View>
  );
}

// The play mark and length over a video's poster.
export function VideoBadge({ durationMs }: { durationMs: number | null }) {
  return (
    <View style={styles.badge}>
      <Icon name="play" size={9} color={colors.nightText} filled />
      {durationMs !== null && <Text style={styles.duration}>{formatDuration(durationMs)}</Text>}
    </View>
  );
}

// Someone else's locked photo.
export function LockTile({ style }: { style?: StyleProp<ViewStyle> }) {
  return (
    <View accessibilityRole="image" accessibilityLabel="잠긴 사진" style={[styles.tile, styles.locked, style]}>
      <Icon name="lock" size={18} color={colors.grey} />
    </View>
  );
}

// "+34": the locked photos that do not fit in the grid.
export function MoreTile({ count, label, style }: { count: number; label: string; style?: StyleProp<ViewStyle> }) {
  return (
    <View accessibilityRole="image" accessibilityLabel={label} style={[styles.tile, styles.locked, style]}>
      <Text style={styles.moreText}>+{count}</Text>
    </View>
  );
}

function coverTile(photo: Photo | undefined, index: number, style: StyleProp<ViewStyle>, children?: ReactNode) {
  if (photo && !isViewable(photo)) return <LockTile key={index} style={style} />;
  return (
    <PhotoThumb key={index} index={index} photoId={photo?.id ?? null} thumbUrl={photo?.thumbUrl ?? null} style={style}>
      {photo?.mediaType === 'video' && <VideoBadge durationMs={photo.durationMs} />}
      {children}
    </PhotoThumb>
  );
}

// The photos that lead a room in the room list, edge to edge: one large and two small.
export function CoverMosaic({ photos, total }: { photos: Photo[]; total: number }) {
  if (total <= 0) return null;
  if (total === 1) {
    return <View aria-hidden>{coverTile(photos[0], 0, styles.wide)}</View>;
  }
  if (total === 2) {
    return (
      <View aria-hidden style={styles.row}>
        {[0, 1].map((index) => coverTile(photos[index], index, styles.square))}
      </View>
    );
  }
  return (
    <View aria-hidden style={[styles.row, { aspectRatio: 1.5 }]}>
      {coverTile(photos[0], 0, { flex: 2 })}
      <View style={{ flex: 1, gap: PHOTO_GAP }}>
        {coverTile(photos[1], 1, { flex: 1 })}
        {coverTile(photos[2], 2, { flex: 1 })}
      </View>
    </View>
  );
}

const STRIP_TILES = 4;

// The row of photos that leads a gathering, edge to edge: the first photos, the last one
// carrying "+N" when there are more.
export function CoverStrip({ photos, total }: { photos: Photo[]; total: number }) {
  if (total <= 0) return null;
  return (
    <View aria-hidden style={styles.row}>
      {Array.from({ length: STRIP_TILES }, (_, index) => {
        if (index >= total) return <View key={index} style={{ flex: 1 }} />;
        const more = index === STRIP_TILES - 1 && total > STRIP_TILES;
        return coverTile(
          photos[index],
          index,
          styles.square,
          more ? (
            <View style={styles.veil}>
              <Text style={[styles.moreText, { color: colors.nightText }]}>+{total - STRIP_TILES}</Text>
            </View>
          ) : undefined,
        );
      })}
    </View>
  );
}

export const COVER_PHOTO_COUNT = STRIP_TILES;

const styles = StyleSheet.create({
  tile: { overflow: 'hidden' },
  row: { flexDirection: 'row', gap: PHOTO_GAP },
  square: { flex: 1, aspectRatio: 1 },
  wide: { aspectRatio: 1.5 },
  locked: { backgroundColor: colors.wash, alignItems: 'center', justifyContent: 'center' },
  veil: { position: 'absolute', top: 0, left: 0, right: 0, bottom: 0, backgroundColor: colors.nightVeil, alignItems: 'center', justifyContent: 'center' },
  badge: {
    position: 'absolute',
    right: 6,
    bottom: 6,
    height: 20,
    paddingHorizontal: 7,
    borderRadius: 10,
    backgroundColor: colors.nightVeil,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
  },
  duration: { fontFamily: font.medium, fontSize: 11, lineHeight: 16, color: colors.nightText },
  moreText: { fontFamily: font.medium, fontSize: 14, letterSpacing: -0.2, color: colors.grey },
});
