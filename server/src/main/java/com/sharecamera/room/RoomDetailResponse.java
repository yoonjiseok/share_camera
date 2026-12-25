package com.sharecamera.room;

import com.sharecamera.gathering.GatheringResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Room fields plus members and the open gathering, as one flat JSON object. */
public record RoomDetailResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        List<Member> members,
        GatheringResponse openGathering) {

    public record Member(UUID userId, String nickname, String profileColor, Instant joinedAt) {}

    public static RoomDetailResponse of(RoomResponse room, List<Member> members, GatheringResponse openGathering) {
        return new RoomDetailResponse(
                room.id(),
                room.name(),
                room.memberCount(),
                room.maxMembers(),
                room.openGatheringId(),
                room.createdAt(),
                members,
                openGathering);
    }
}
