package com.sharecamera.room;

import java.time.Instant;
import java.util.UUID;

/** @param subscribed whether a subscription's benefits are in force for the room (paid period or grace) */
public record RoomResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        boolean subscribed) {}
