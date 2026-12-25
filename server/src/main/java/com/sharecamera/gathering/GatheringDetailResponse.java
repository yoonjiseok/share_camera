package com.sharecamera.gathering;

import java.time.Instant;
import java.util.UUID;

/**
 * Gathering fields plus the limit state, as one flat JSON object.
 *
 * @param photoLimit the free limit that applies to this gathering; null when the room is
 *     subscribed or the gathering is exempt (the room's first gathering)
 * @param visibleCount photos that are not locked
 * @param lockedCount photos over the limit
 */
public record GatheringDetailResponse(
        UUID id,
        UUID roomId,
        String name,
        String status,
        Instant startedAt,
        Instant endedAt,
        int photoCount,
        Integer photoLimit,
        int visibleCount,
        int lockedCount,
        boolean limitExempt) {}
