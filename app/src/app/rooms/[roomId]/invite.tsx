import { Redirect, useLocalSearchParams } from 'expo-router';

import { roomQrPath } from '../../../room/roomScreen';

// Inviting is a tab of the room screen; this keeps the old address working.
export default function RoomInviteScreen() {
  const { roomId } = useLocalSearchParams<{ roomId: string }>();
  return <Redirect href={roomQrPath(roomId)} />;
}
