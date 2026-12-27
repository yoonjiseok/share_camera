import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Text, View } from 'react-native';

import { api } from '../api';
import { ApiError, serverMessage } from '../api/errors';
import type { Gathering, PrepaidState, RoomDetail } from '../api/types';
import { gatheringCaption } from '../gathering/label';
import { DateField } from '../plan/DateField';
import { dayOf, ddayLabel, EVENT_DATE_FIXED, eventDateControl, eventDay, koreanDay, lastEventDay, lastUploadDay, nearCap, windowState } from '../plan/dates';
import { validEventDate } from '../plan/PrepaidFields';
import { photoCountText } from '../plan/wording';
import { NewLinkSuggestion } from '../room/NewLinkSuggestion';
import { Alert } from '../ui/alert';
import { Avatar, Banner, Button, Chevron, Row, Sheet, SheetItem } from '../ui/components';
import { ShareRoomButton } from '../ui/ShareRoomButton';
import { colors, GUTTER, spacing, type } from '../ui/theme';
import { formatBytes } from '../ui/format';

const STATES = {
  before: '올리기 전',
  during: '올리는 중',
  after: '올리기 끝남 · 보기와 내려받기만',
};

// What stands above an event room's album: the day, where the upload period is, who came.
export function EventHeader({
  room,
  prepaid,
  earlier,
}: {
  room: RoomDetail;
  prepaid: PrepaidState;
  earlier: Gathering[];
}) {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [date, setDate] = useState<string | null>(null);
  const [showEarlier, setShowEarlier] = useState(false);
  const phase = windowState(prepaid);
  const withPhotos = earlier.filter((gathering) => gathering.photoCount > 0);

  const move = useMutation({
    mutationFn: (value: string) => api.changeEventDate(room.id, value),
    onSuccess: (updated) => {
      setDate(null);
      queryClient.setQueryData(['room', room.id], updated);
      void queryClient.invalidateQueries({ queryKey: ['gathering', prepaid.eventGatheringId] });
      void queryClient.invalidateQueries({ queryKey: ['invite', room.id] });
    },
    onError: (error) => {
      // A photo arrived meanwhile: close the sheet and show the date as fixed.
      if (error instanceof ApiError && error.code === 'EVENT_DATE_LOCKED') {
        setDate(null);
        void queryClient.invalidateQueries({ queryKey: ['room', room.id] });
      }
      Alert.alert('날짜를 바꾸지 못했어요', serverMessage(error));
    },
  });

  const dateControl = eventDateControl(room.createdByMe, prepaid.canChangeEventDate);
  const left = prepaid.maxPhotosPerUploader - prepaid.myPhotoCount;

  return (
    <View>
      <View style={{ paddingHorizontal: GUTTER, paddingTop: spacing.md, paddingBottom: spacing.lg, gap: 2 }}>
        <Text style={type.title}>
          {eventDay(prepaid.eventDate)} · {ddayLabel(prepaid.eventDate)}
        </Text>
        <Text style={type.bodyMedium}>{STATES[phase]}</Text>
        <Text style={type.caption}>
          올리는 기간 {dayOf(prepaid.uploadFrom)} ~ {lastUploadDay(prepaid.uploadUntil)}
        </Text>
        <Text style={type.caption}>
          참여 {room.memberCount} / {room.maxMembers}명 · 사진 {prepaid.photoCount.toLocaleString('ko-KR')}장
        </Text>
        {room.video.allowed && phase !== 'after' && (
          <Text style={type.caption}>
            동영상 {room.video.uploaderCount}/{room.video.perUploader}개 · 방 {formatBytes(room.video.roomBytesUsed)} /{' '}
            {formatBytes(room.video.roomBytesLimit)}
          </Text>
        )}
        {dateControl === 'fixed' && <Text style={type.caption}>{EVENT_DATE_FIXED}</Text>}
        {dateControl === 'change' && (
          <View style={{ alignItems: 'flex-start', marginLeft: -spacing.md }}>
            <Button title="행사 날짜 바꾸기" variant="text" size="sm" onPress={() => setDate(prepaid.eventDate)} />
          </View>
        )}
      </View>

      {nearCap(prepaid.photoCount, prepaid.maxPhotos) && (
        <Banner
          title={prepaid.photoCount >= prepaid.maxPhotos ? '방의 사진이 가득 찼어요' : '방의 사진이 거의 가득 찼어요'}
          message={`${prepaid.photoCount.toLocaleString('ko-KR')}장 / ${photoCountText(prepaid.maxPhotos)}`}
        />
      )}
      {phase === 'during' && nearCap(prepaid.myPhotoCount, prepaid.maxPhotosPerUploader) && (
        <Banner
          tone="neutral"
          title={left > 0 ? `${left}장 더 올릴 수 있어요` : '올릴 수 있는 사진을 다 올렸어요'}
          message={`한 사람은 ${photoCountText(prepaid.maxPhotosPerUploader)}까지 올릴 수 있어요`}
        />
      )}

      <View style={{ paddingHorizontal: GUTTER }}>
        <Row
          last={withPhotos.length === 0}
          label={`참여 ${room.memberCount}명, 친구 초대하기`}
          onPress={() => router.push(`/rooms/${room.id}/invite`)}>
          <View style={{ flexDirection: 'row' }}>
            {room.memberPreview.slice(0, 5).map((member, index) => (
              <View
                key={member.userId}
                style={{ marginLeft: index === 0 ? 0 : -8, borderRadius: 16, borderWidth: 2, borderColor: colors.surface }}>
                <Avatar nickname={member.nickname} color={member.profileColor} size={28} />
              </View>
            ))}
          </View>
          <Text numberOfLines={1} style={[type.body, { flex: 1 }]}>
            친구 초대하기
          </Text>
          <Chevron />
        </Row>
        {withPhotos.length > 0 && (
          <Row last label="행사 전에 모은 사진" onPress={() => setShowEarlier(true)}>
            <Text style={[type.body, { flex: 1 }]}>행사 전에 모은 사진</Text>
            <Text style={type.caption}>모임 {withPhotos.length}개</Text>
            <Chevron />
          </Row>
        )}
      </View>
      {phase !== 'after' && (
        <View style={{ paddingHorizontal: GUTTER, paddingBottom: spacing.sm }}>
          <ShareRoomButton roomId={room.id} roomName={room.name} />
        </View>
      )}
      {room.inviteLinkPredatesKick && <NewLinkSuggestion roomId={room.id} />}

      <Sheet visible={date !== null} title="행사 날짜 바꾸기" onClose={() => setDate(null)}>
        <Text style={[type.caption, { marginBottom: spacing.lg }]}>
          올리는 기간과 보관 기간도 함께 옮겨져요. 사진이 올라오기 전까지만 바꿀 수 있어요.
        </Text>
        <DateField label="행사 날짜" value={date ?? ''} min={koreanDay()} max={lastEventDay()} onChange={setDate} />
        <Button
          title="날짜 바꾸기"
          style={{ marginTop: spacing.lg }}
          disabled={!validEventDate(date ?? '') || date === prepaid.eventDate}
          loading={move.isPending}
          onPress={() => date && move.mutate(date)}
        />
      </Sheet>
      <Sheet visible={showEarlier} title="행사 전에 모은 사진" onClose={() => setShowEarlier(false)}>
        {withPhotos.map((gathering) => (
          <SheetItem
            key={gathering.id}
            title={`${gathering.name} · ${gatheringCaption(gathering)} · ${gathering.photoCount}장`}
            onPress={() => {
              setShowEarlier(false);
              router.push(`/gatherings/${gathering.id}`);
            }}
          />
        ))}
      </Sheet>
    </View>
  );
}
