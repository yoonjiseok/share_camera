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

    /**
     * The caller's per-room notification switches, one per notification kind.
     *
     * @param lockedExpiring the "삭제 예정" kind: locked photos about to be deleted, and the
     *     notice before a lapsed subscription's grace period ends
     * @param summary the summary after a gathering ended
     * @param reminder the nudge when the room has not met for a while
     */
    public record Notifications(
            boolean gathering,
            boolean newPhoto,
            boolean limit,
            boolean lockedExpiring,
            boolean summary,
            boolean reminder) {}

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
