import { Image } from 'expo-image';
import type { ReactNode } from 'react';
import { StyleSheet, Text, View, type StyleProp, type ViewStyle } from 'react-native';

import { isViewable } from '../album/limit';
import { forgetUrl, stableUrl } from '../album/stableUrl';
import type { Photo } from '../api/types';
import { Icon } from './Icon';
import { colors, font, radius, tints } from './theme';

type Props = {
  // Null: nothing to show yet (placeholder tint only).
  photoId: string | null;
  thumbUrl: string | null;
  // Position in the grid; picks the placeholder tint.
  index: number;
  label?: string;
  children?: ReactNode;
  style?: StyleProp<ViewStyle>;
};

// A square photo tile. Shows a soft tint until the thumbnail has loaded.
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

// Someone else's locked photo.
export function LockTile({ style }: { style?: StyleProp<ViewStyle> }) {
  return (
    <View accessibilityRole="image" accessibilityLabel="잠긴 사진" style={[styles.tile, styles.dark, style]}>
      <Icon name="lock" size={22} color={colors.surface} />
    </View>
  );
}

// "+34": the photos that do not fit in the row.
export function MoreTile({ count, label, style }: { count: number; label: string; style?: StyleProp<ViewStyle> }) {
  return (
    <View accessibilityRole="image" accessibilityLabel={label} style={[styles.tile, styles.dark, style]}>
      <Text style={{ fontFamily: font.bold, fontSize: 15, color: colors.surface }}>+{count}</Text>
    </View>
  );
}

const COVER_TILES = 4;

// The row of thumbnails on a room or gathering card: the first photos, then "+N".
export function CoverRow({ photos, total }: { photos: Photo[]; total: number }) {
  if (total <= 0) return null;
  return (
    <View aria-hidden style={{ flexDirection: 'row', gap: 6 }}>
      {Array.from({ length: COVER_TILES }, (_, index) => {
        const photo = photos[index];
        if (index === COVER_TILES - 1 && total > COVER_TILES) {
          return <MoreTile key={index} count={total - (COVER_TILES - 1)} label="" style={styles.fill} />;
        }
        if (photo && !isViewable(photo)) return <LockTile key={index} style={styles.fill} />;
        return index < total ? (
          <PhotoThumb
            key={index}
            index={index}
            photoId={photo?.id ?? null}
            thumbUrl={photo?.thumbUrl ?? null}
            style={styles.fill}
          />
        ) : (
          <View key={index} style={{ flex: 1 }} />
        );
      })}
    </View>
  );
}

export const COVER_PHOTO_COUNT = COVER_TILES;

const styles = StyleSheet.create({
  // Sized by the caller: `fill` inside a row, or an explicit width and height in a grid.
  tile: { aspectRatio: 1, borderRadius: radius.tile, overflow: 'hidden' },
  fill: { flex: 1 },
  dark: { backgroundColor: colors.lockTile, alignItems: 'center', justifyContent: 'center' },
});
