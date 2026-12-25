package com.sharecamera.subscription;

import java.time.Instant;
import java.util.UUID;

/**
 * A room's subscription as the app sees it.
 *
 * @param status "none" when the room never had a subscription, else active / grace / expired
 * @param mine whether the caller is the payer
 * @param subscribedElsewhere whether the caller already pays for another room (one person pays for one room)
 */
public record SubscriptionResponse(
        String status,
        UUID payerId,
        boolean mine,
        Instant currentPeriodEnd,
        Instant graceUntil,
        int priceKrw,
        boolean subscribedElsewhere) {}
