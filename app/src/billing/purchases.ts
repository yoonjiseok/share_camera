import { Linking, Platform } from 'react-native';
import Purchases from 'react-native-purchases';

import { config } from '../config';

// Personal subscription through the store's in-app purchase, managed by RevenueCat.
// One subscription covers every room the subscriber is a member of.
// The server learns about the purchase from RevenueCat's webhook, not from the app.
// The browser preview uses purchases.web.ts.

export type PurchaseOutcome = 'purchased' | 'cancelled';

export class BillingError extends Error {
  constructor(readonly reason: 'not_configured' | 'no_product' | 'failed') {
    super(reason);
    this.name = 'BillingError';
  }
}

export const billingAvailable = config.revenueCatKey !== null;

let configuredFor: string | null = null;

// RevenueCat's app user id is our user id: that is all the server needs from the webhook.
async function ensureConfigured(userId: string): Promise<void> {
  if (!config.revenueCatKey) throw new BillingError('not_configured');
  if (configuredFor === null) {
    Purchases.configure({ apiKey: config.revenueCatKey, appUserID: userId });
  } else if (configuredFor !== userId) {
    await Purchases.logIn(userId);
  }
  configuredFor = userId;
}

async function monthlyPackage() {
  const offerings = await Purchases.getOfferings();
  const found = offerings.current?.monthly ?? offerings.current?.availablePackages[0];
  if (!found) throw new BillingError('no_product');
  return found;
}

// The store's own price text for the monthly plan (e.g. "₩3,900"), or null when unavailable.
export async function getStorePrice(userId: string): Promise<string | null> {
  try {
    await ensureConfigured(userId);
    return (await monthlyPackage()).product.priceString;
  } catch {
    return null;
  }
}

export async function purchaseSubscription(userId: string): Promise<PurchaseOutcome> {
  await ensureConfigured(userId);
  try {
    await Purchases.purchasePackage(await monthlyPackage());
    return 'purchased';
  } catch (error) {
    if (error instanceof BillingError) throw error;
    if ((error as { userCancelled?: boolean | null }).userCancelled) return 'cancelled';
    throw new BillingError('failed');
  }
}

// Restores a subscription bought earlier with the same store account.
export async function restoreSubscription(userId: string): Promise<void> {
  await ensureConfigured(userId);
  try {
    await Purchases.restorePurchases();
  } catch {
    throw new BillingError('failed');
  }
}

export async function signOutOfBilling(): Promise<void> {
  if (configuredFor === null) return;
  configuredFor = '';
  try {
    await Purchases.logOut();
  } catch {
    // Already anonymous.
  }
}

// Subscriptions are cancelled in the store, not in the app.
export function openSubscriptionManagement(): void {
  void Linking.openURL(
    Platform.OS === 'ios'
      ? 'https://apps.apple.com/account/subscriptions'
      : 'https://play.google.com/store/account/subscriptions',
  );
}

export const storeName = Platform.OS === 'ios' ? 'App Store' : 'Google Play';
