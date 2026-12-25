package com.sharecamera.subscription;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Whether a room is a subscribed room, and thanks to whom.
 *
 * @param subscribed at least one current member has an active subscription
 * @param coveredByMe the caller is one of them
 * @param subscriberIds the current members with an active subscription
 * @param coverageEndedAt when the room stopped being a subscribed room; null while subscribed
 *     and for a room that never was
 * @param retentionUntil coverageEndedAt + graceDays: until then the room's existing photos
 *     are exempt from the free retention; null when coverageEndedAt is null
 */
public record RoomCoverageResponse(
        boolean subscribed,
        boolean coveredByMe,
        List<UUID> subscriberIds,
        Instant coverageEndedAt,
        Instant retentionUntil,
        int priceKrw,
        int freeRetentionDays,
        int lockRetentionDays,
        int graceDays) {}
