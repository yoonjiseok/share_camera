import { useQuery } from '@tanstack/react-query';

import { api } from '../api';
import { Button } from './components';
import { shareLink } from './share';

// "카카오톡으로 방 링크 공유". The link is loaded ahead of the tap: a browser opens the share
// sheet only straight from a tap.
export function ShareRoomButton({ roomId, roomName }: { roomId: string; roomName: string }) {
  const invite = useQuery({ queryKey: ['invite', roomId], queryFn: () => api.getCurrentInvite(roomId) });
  return (
    <Button
      title="카카오톡으로 방 링크 공유"
      variant="outline"
      size="md"
      disabled={!invite.data}
      onPress={() => invite.data && void shareLink(invite.data.url, roomName)}
    />
  );
}
