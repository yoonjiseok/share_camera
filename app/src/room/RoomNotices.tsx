import { useRouter } from 'expo-router';
import { View } from 'react-native';

import { deletionNotice, pastLockedNotice } from '../album/banners';
import type { LimitSummary } from '../album/limit';
import type { RoomDetail } from '../api/types';
import { dayOf, momentOf, stillKept } from '../plan/dates';
import { useCancelSubscription } from '../plan/useCancelSubscription';
import { usePlans } from '../plan/usePlans';
import { Banner } from '../ui/components';
import { formatDate } from '../ui/format';
import { spacing } from '../ui/theme';
import { NewLinkSuggestion } from './NewLinkSuggestion';

// The notices of a free or subscription room. An event room's are in its album header.

// What needs attention: above the photos. `open`: the open gathering's figures, null until
// they are known or when none is open.
export function RoomWarnings({ room, open }: { room: RoomDetail; open: LimitSummary | null }) {
  const router = useRouter();
  const plans = usePlans();
  const toPlan = () => router.push(`/rooms/${room.id}/plan`);
  const lockDays = plans.data?.free.lockRetentionDays;
  // Set after the room's plan ended (subscription over, or refunded): photos are kept until then.
  const keptUntil = room.subscription ? null : stillKept(room.retentionUntil);
  // Held back until the open gathering's own count is known, so it is not counted twice.
  const pastLocked = room.openGathering && !open ? null : pastLockedNotice(room, open?.lockedCount ?? 0);
  const deletion = deletionNotice(room);

  return (
    <View>
      {room.inviteLinkPredatesKick && <NewLinkSuggestion roomId={room.id} />}

      {open?.state === 'near' && (
        <View style={gap}>
          <Banner
            tone="neutral"
            title={`한도 임박 · ${open.countLabel}`}
            message="한도를 넘은 사진은 친구들에게 잠겨 보여요"
            action="방 종류 보기"
            onAction={toPlan}
          />
        </View>
      )}

      {open && open.lockedCount > 0 && (
        <View style={gap}>
          <Banner
            title={`무료 ${open.limit}장을 넘었어요`}
            message={`${open.lockedCount}장이 잠겨 있어요${lockDays ? ` · ${lockDays}일 안에 방 종류를 바꾸면 풀려요` : ''}`}
            action="전부 보기"
            onAction={toPlan}
          />
        </View>
      )}

      {pastLocked && (
        <View style={gap}>
          <Banner
            title={`지난 모임 사진 ${pastLocked.count}장이 잠겨 있어요`}
            message={`${formatDate(pastLocked.expiresAt)}부터 지워져요. 그 전에 방 종류를 바꾸면 모두 풀려요`}
            action="방 종류 보기"
            onAction={toPlan}
          />
        </View>
      )}

      {deletion && (
        <View style={gap}>
          <Banner
            title={`사진 ${deletion.photoCount}장이 곧 지워져요`}
            message={`${formatDate(deletion.at)}부터 지워져요. 그 전에 내려받거나 방 종류를 바꿔 주세요`}
            action="방 종류 보기"
            onAction={toPlan}
          />
        </View>
      )}

      {keptUntil && (
        <View style={gap}>
          <Banner
            title="무료 방으로 돌아왔어요"
            message={`지금까지 모은 사진은 ${dayOf(keptUntil)}까지 보관돼요. 새 사진에는 무료 한도가 적용돼요`}
            action="방 종류 보기"
            onAction={toPlan}
          />
        </View>
      )}
    </View>
  );
}

// Where the room stands with its plan: nothing urgent, so it goes below.
export function PlanNotice({ room }: { room: RoomDetail }) {
  const router = useRouter();
  const { confirmCancel, cancelling } = useCancelSubscription();
  const toPlan = () => router.push(`/rooms/${room.id}/plan`);
  const { subscription, createdByMe } = room;

  if (subscription) {
    return (
      <Banner
        tone="neutral"
        title={
          subscription.cancelRequestedAt
            ? `구독을 해지했어요 · ${momentOf(subscription.currentPeriodEnd)}까지`
            : `구독 방 · ${momentOf(subscription.currentPeriodEnd)}까지`
        }
        message={`${subscription.paidByMe ? '내가 결제 중이에요. ' : '방 만든 사람이 결제 중이에요. '}${
          subscription.cancelRequestedAt ? '그 뒤에는 무료 방이 돼요' : '구독하는 동안 장수 제한 없이 계속 보관해요'
        }`}
        action={subscription.paidByMe && !subscription.cancelRequestedAt && !cancelling ? '구독 해지' : undefined}
        onAction={() => confirmCancel(room.id, subscription.currentPeriodEnd)}
      />
    );
  }
  // The warning above says it.
  if (stillKept(room.retentionUntil)) return null;
  return (
    <Banner
      tone="neutral"
      title="무료로 쓰는 중이에요"
      message={createdByMe ? '행사나 정기 모임에 맞게 바꿀 수 있어요' : '방 종류는 방을 만든 사람이 바꿀 수 있어요'}
      action={createdByMe ? '방 종류 바꾸기' : '방 종류 보기'}
      onAction={toPlan}
    />
  );
}

const gap = { marginBottom: spacing.sm };
