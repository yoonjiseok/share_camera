package com.sharecamera.room;

import java.time.Instant;
import java.util.UUID;

/**
 * @param maxMembers the member cap of the room's plan (and prepaid tier); applies to new
 *     joins only, so it can be below memberCount
 * @param plan free / prepaid / subscription
 */
public record RoomResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        String plan) {}
