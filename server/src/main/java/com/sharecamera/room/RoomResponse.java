package com.sharecamera.room;

import java.time.Instant;
import java.util.UUID;

/**
 * @param subscribed whether the room is a subscribed room: at least one current member has an
 *     active subscription (no photo limit, no locking, photos are kept)
 */
public record RoomResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        boolean subscribed) {}
