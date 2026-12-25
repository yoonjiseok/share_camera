package com.sharecamera.room;

import com.sharecamera.gathering.GatheringResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Room fields plus members, the open gathering and the caller's notification switches, as one flat JSON object. */
public record RoomDetailResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        boolean subscribed,
        List<Member> members,
        GatheringResponse openGathering,
        Notifications notifications) {

    public record Member(UUID userId, String nickname, String profileColor, Instant joinedAt) {}

    /** The caller's per-room notification switches. */
    public record Notifications(boolean gathering, boolean newPhoto) {}

    public static RoomDetailResponse of(
            RoomResponse room, List<Member> members, GatheringResponse openGathering, Notifications notifications) {
        return new RoomDetailResponse(
                room.id(),
                room.name(),
                room.memberCount(),
                room.maxMembers(),
                room.openGatheringId(),
                room.createdAt(),
                room.subscribed(),
                members,
                openGathering,
                notifications);
    }
}
