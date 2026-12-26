package com.sharecamera.room;

import com.sharecamera.gathering.GatheringResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Room fields plus members, the open gathering and what the banners need, as one flat JSON
 * object.
 *
 * @param lockedPhotos the room's locked photos; null when there are none
 * @param photoDeletion the next photos the free retention will delete; null in a subscribed
 *     room and while no ended gathering has photos
 * @param deletionNoticeDays how long before a deletion the "삭제 예정" banner is shown
 */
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
        LockedPhotos lockedPhotos,
        PhotoDeletion photoDeletion,
        int deletionNoticeDays) {

    public record Member(UUID userId, String nickname, String profileColor, Instant joinedAt) {}

    /** @param expiresAt when the first of them is deleted */
    public record LockedPhotos(int count, Instant expiresAt) {}

    /**
     * @param at from when the photos are due (the nightly job after it deletes them)
     * @param photoCount how many are due then
     */
    public record PhotoDeletion(Instant at, int photoCount) {}

    public static RoomDetailResponse of(
            RoomResponse room,
            List<Member> members,
            GatheringResponse openGathering,
            LockedPhotos lockedPhotos,
            PhotoDeletion photoDeletion,
            int deletionNoticeDays) {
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
                lockedPhotos,
                photoDeletion,
                deletionNoticeDays);
    }
}
