package com.sharecamera.subscription;

import java.time.Instant;

/**
 * The caller's own subscription.
 *
 * @param status "none" when the caller never subscribed, else active / expired
 * @param freeRetentionDays days a room that is not subscribed keeps a gathering's photos after it ended
 * @param lockRetentionDays days a locked photo is kept before it is deleted
 * @param graceDays days after a room stopped being a subscribed room during which its photos are still kept
 */
public record MySubscriptionResponse(
        String status,
        Instant currentPeriodEnd,
        int priceKrw,
        int freeRetentionDays,
        int lockRetentionDays,
        int graceDays) {}
