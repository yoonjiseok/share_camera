import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, FlatList, Pressable, Text, useWindowDimensions, View } from 'react-native';
import QRCode from 'react-native-qrcode-svg';

import { api } from '../api';
import { errorMessage, isRoomClosed, isRoomDeleted, serverMessage } from '../api/errors';
import type { RoomDetail } from '../api/types';
import { Avatar, Button, Row, Section } from '../ui/components';
import { formatDate } from '../ui/format';
import { copyLink, shareLink } from '../ui/share';
import { colors, font, GUTTER, spacing, type } from '../ui/theme';
import { NewLinkSuggestion } from './NewLinkSuggestion';
import { qrSize, roomQrDisplayPath } from './roomScreen';
import { useMembers } from './useMembers';
import { useNewInvite } from './useNewInvite';

const JUST_JOINED_MS = 5 * 60_000;

// The room screen's "QR 초대" tab: the code, the link, and who has come in.
export function InviteTab({
  room,
  updatedAt,
  onClosed,
}: {
  room: RoomDetail;
  // When `room` was fetched.
  updatedAt: number;
  onClosed: (deleted: boolean) => void;
}) {
  const { id: roomId, name, memberCount, maxMembers, plan, createdByMe } = room;
  const router = useRouter();
  const queryClient = useQueryClient();
  const viewport = useWindowDimensions();
  const [copied, setCopied] = useState(false);
  const list = useMembers(roomId);
  // The list itself is not polled: it is reloaded when the count changed, while it is still
  // a single page.
  const counted = useRef(memberCount);
  const pages = list.data?.pages.length ?? 0;
  useEffect(() => {
    if (counted.current === memberCount) return;
    counted.current = memberCount;
    if (pages <= 1) void queryClient.invalidateQueries({ queryKey: ['members', roomId] });
  }, [memberCount, pages, queryClient, roomId]);
  const invite = useQuery({ queryKey: ['invite', roomId], queryFn: () => api.getCurrentInvite(roomId) });
  const { confirmNewInvite, creating } = useNewInvite(roomId);

  const errors = [invite.error, list.error];
  const closed = errors.some(isRoomClosed);
  const deleted = errors.some(isRoomDeleted);
  useEffect(() => {
    if (closed) onClosed(deleted);
  }, [closed, deleted, onClosed]);

  // In an event room only its creator may replace the link.
  const mayReplaceLink = plan !== 'prepaid' || createdByMe;
  const size = qrSize(viewport.width, viewport.height, GUTTER);

  async function copy(url: string) {
    if (await copyLink(url)) {
      setCopied(true);
      setTimeout(() => setCopied(false), 2000);
    }
  }

  return (
    // A list, so that an event's hundreds of guests are rendered as they are scrolled to.
    <FlatList
      style={{ flex: 1 }}
      data={list.members}
      onEndReached={list.loadMore}
      onEndReachedThreshold={0.6}
      keyExtractor={(member) => member.userId}
      contentContainerStyle={{ paddingBottom: spacing.xxl }}
      ListHeaderComponent={
        <>
          <Section style={{ paddingTop: spacing.lg }}>
            <View style={{ alignItems: 'center', justifyContent: 'center', minHeight: size }}>
              {invite.data ? (
                <Pressable
                  accessibilityRole="button"
                  accessibilityLabel="초대 QR 코드, 크게 띄우기"
                  onPress={() => router.push(roomQrDisplayPath(roomId))}>
                  <QRCode value={invite.data.url} size={size} color={colors.ink} backgroundColor={colors.surface} />
                </Pressable>
              ) : invite.isError ? (
                <View style={{ alignItems: 'center', gap: spacing.md }}>
                  <Text style={[type.caption, { textAlign: 'center' }]}>{serverMessage(invite.error)}</Text>
                  <Button title="다시 시도" variant="outline" size="md" onPress={() => void invite.refetch()} />
                </View>
              ) : (
                <ActivityIndicator accessibilityLabel="불러오는 중" size="small" color={colors.grey} />
              )}
            </View>
            {invite.data && (
              <Button
                title="QR만 크게 띄우기"
                variant="outline"
                size="md"
                style={{ marginTop: spacing.sm }}
                onPress={() => router.push(roomQrDisplayPath(roomId))}
              />
            )}
            <View style={{ alignItems: 'center', paddingVertical: spacing.lg }}>
              <Text style={[type.body, { fontFamily: font.medium, fontSize: 18, lineHeight: 27, textAlign: 'center' }]}>
                카메라로 찍으면 바로 들어와요
              </Text>
              <Text style={type.caption}>
                {memberCount}명 들어옴 · 최대 {maxMembers}명
              </Text>
            </View>
            {invite.data && (
              <View style={{ gap: spacing.sm }}>
                <Button title="링크 보내기" icon="share" onPress={() => void shareLink(invite.data.url, name)} />
                <Button
                  title={copied ? '복사했어요' : '링크 복사'}
                  variant="outline"
                  onPress={() => void copy(invite.data.url)}
                />
                <Text style={[type.small, { textAlign: 'center' }]}>
                  {formatDate(invite.data.expiresAt)}까지 쓸 수 있어요
                </Text>
                {mayReplaceLink && (
                  <Button
                    title="새 링크 만들기"
                    variant="text"
                    size="sm"
                    loading={creating}
                    onPress={confirmNewInvite}
                  />
                )}
              </View>
            )}
          </Section>

          {room.inviteLinkPredatesKick && <NewLinkSuggestion roomId={roomId} />}

          <View
            style={{
              flexDirection: 'row',
              alignItems: 'center',
              paddingLeft: GUTTER,
              paddingRight: GUTTER - spacing.md,
              marginTop: spacing.xl,
            }}>
            <Text accessibilityRole="header" style={[type.label, { flex: 1 }]}>
              들어온 친구 {memberCount}명
            </Text>
            <Button
              title="모두 보기"
              variant="text"
              size="sm"
              label="참여자 모두 보기"
              onPress={() => router.push(`/rooms/${roomId}/members`)}
            />
          </View>
        </>
      }
      renderItem={({ item: member, index }) => (
        <Section>
          <Row last={index === list.members.length - 1}>
            <Avatar nickname={member.nickname} color={member.profileColor} size={28} />
            <Text numberOfLines={1} style={[type.body, { flex: 1 }]}>
              {member.nickname ?? '새 친구'}
            </Text>
            <Text style={type.small}>
              {updatedAt - new Date(member.joinedAt).getTime() < JUST_JOINED_MS ? '방금 들어옴' : '들어옴'}
            </Text>
          </Row>
        </Section>
      )}
      ListFooterComponent={
        list.isError ? (
          <Section style={{ alignItems: 'flex-start', gap: spacing.sm, paddingTop: spacing.md }}>
            <Text style={type.caption}>{errorMessage(list.error)}</Text>
            <Button title="다시 시도" variant="outline" size="sm" onPress={() => void list.refetch()} />
          </Section>
        ) : list.isPending || list.isFetchingNextPage ? (
          <ActivityIndicator accessibilityLabel="불러오는 중" size="small" color={colors.grey} style={{ margin: spacing.lg }} />
        ) : undefined
      }
    />
  );
}
