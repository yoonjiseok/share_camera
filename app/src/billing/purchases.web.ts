import { api } from '../api';

// Browser preview only: no store. "Buying" flips the room's subscription through the
// server's local-only dev endpoint, so the unlocked state can be reviewed.

export type PurchaseOutcome = 'purchased' | 'cancelled';

export class BillingError extends Error {
  constructor(readonly reason: 'not_configured' | 'no_product' | 'failed') {
    super(reason);
    this.name = 'BillingError';
  }
}

export const billingAvailable = true;

export async function getStorePrice(_userId: string): Promise<string | null> {
  return null;
}

export async function purchaseRoomSubscription(_userId: string, roomId: string): Promise<PurchaseOutcome> {
  if (!window.confirm('미리보기: 실제 결제 없이 이 방을 구독 상태로 바꿀까요?')) return 'cancelled';
  try {
    await api.devSetSubscription(roomId, true);
    return 'purchased';
  } catch {
    throw new BillingError('failed');
  }
}

export async function restoreRoomSubscription(_userId: string, _roomId: string): Promise<void> {
  throw new BillingError('not_configured');
}

export async function signOutOfBilling(): Promise<void> {}

// Preview: "manage subscription" turns the dev subscription off again.
export function openSubscriptionManagement(roomId?: string): void {
  if (roomId && window.confirm('미리보기: 이 방의 구독을 끌까요?')) {
    void api.devSetSubscription(roomId, false).then(() => window.location.reload());
  }
}

export const storeName = '스토어';
