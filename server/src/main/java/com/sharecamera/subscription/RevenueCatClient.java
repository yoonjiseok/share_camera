package com.sharecamera.subscription;

import java.time.Instant;
import java.util.Optional;

/** Asks RevenueCat for the current state of a store subscription. An interface so tests can stub the network call. */
public interface RevenueCatClient {

    /**
     * @param store "app_store" or "play_store"; any other store RevenueCat reports is passed through as is
     * @param expiresAt end of the period RevenueCat currently has for the subscription
     */
    record StoreSubscription(String store, Instant expiresAt) {}

    /** False when no API key is configured; the reconciliation then does nothing. */
    boolean enabled();

    /**
     * @param appUserId our user id of the payer (the RevenueCat app user id)
     * @return empty when RevenueCat has no subscription with an expiry for this user and product
     */
    Optional<StoreSubscription> findSubscription(String appUserId, String productId);
}
