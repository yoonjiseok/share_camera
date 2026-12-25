package com.sharecamera.room;

import java.time.Instant;
import java.util.UUID;

public record RoomResponse(
        UUID id, String name, int memberCount, int maxMembers, UUID openGatheringId, Instant createdAt) {}
