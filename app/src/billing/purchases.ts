import { api } from '../api';

// Placeholder until room payment replaces this: there is no store on the web. "Buying" flips the user's own subscription through the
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

export async function purchaseSubscription(_userId: string): Promise<PurchaseOutcome> {
  if (!window.confirm('미리보기: 실제 결제 없이 내 계정을 구독 상태로 바꿀까요?')) return 'cancelled';
  try {
    await api.devSetMySubscription(true);
    return 'purchased';
  } catch {
    throw new BillingError('failed');
  }
}

export async function restoreSubscription(_userId: string): Promise<void> {
  throw new BillingError('not_configured');
}

export async function signOutOfBilling(): Promise<void> {}

// Preview: "manage subscription" turns the dev subscription off again.
export function openSubscriptionManagement(): void {
  if (window.confirm('미리보기: 내 구독을 끌까요?')) {
    void api.devSetMySubscription(false).then(() => window.location.reload());
  }
}

export const storeName = '스토어';
