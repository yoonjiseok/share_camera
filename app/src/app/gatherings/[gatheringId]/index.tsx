import { useLocalSearchParams } from 'expo-router';

import { AlbumView } from '../../../album/AlbumView';

export default function AlbumScreen() {
  const { gatheringId } = useLocalSearchParams<{ gatheringId: string }>();
  return <AlbumView key={gatheringId} gatheringId={gatheringId} />;
}
