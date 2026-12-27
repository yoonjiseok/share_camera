package com.sharecamera.room;

import com.sharecamera.gathering.GatheringResponse;
import com.sharecamera.payment.Payment;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Room fields plus a preview of the members, the open gathering, the plan and what the banners need, as one
 * flat JSON object.
 *
 * @param memberPreview the first members by join time; memberCount says how many there are and
 *     GET /v1/rooms/{roomId}/members lists them all
 * @param lockedPhotos the room's locked photos; null when there are none
 * @param photoDeletion the next photos that will be deleted: by the free retention, or at a
 *     prepaid room's keep-until; null in a subscribed room and while there are none
 * @param deletionNoticeDays how long before a deletion the "삭제 예정" banner is shown
 * @param createdByMe the caller made the room, and therefore is the one who pays
 * @param canActivatePrepaid the caller may make this room a prepaid room
 * @param canStartSubscription the caller may subscribe this room
 * @param prepaid null unless the plan is prepaid
 * @param subscription null unless the plan is subscription
 * @param coverageEndedAt when the room's subscription ended; null otherwise
 * @param retentionUntil until then the photos of a room whose subscription ended are kept
 * @param inviteLinkPredatesKick for the creator only: the usable invite link is older than a
 *     kick, so whoever was kicked may come back with it under a new nickname
 * @param canStartGathering a member may start a gathering now
 * @param gatheringStartBlock why not, as the error code a start would answer:
 *     GATHERING_ALREADY_OPEN, PREPAID_GATHERING_FIXED or FREE_ROOM_DAILY_LIMIT; null if they may
 * @param nextGatheringStartAt with FREE_ROOM_DAILY_LIMIT, when the next one can be started
 * @param payment the payment the room's plan rests on, with whether it can be refunded; null
 *     for everyone but its payer
 * @param video what the room takes in videos, with what counts against the caps now
 */
public record RoomDetailResponse(
        UUID id,
        String name,
        int memberCount,
        int maxMembers,
        UUID openGatheringId,
        Instant createdAt,
        String plan,
        List<Member> memberPreview,
        GatheringResponse openGathering,
        LockedPhotos lockedPhotos,
        PhotoDeletion photoDeletion,
        int deletionNoticeDays,
        boolean createdByMe,
        boolean canActivatePrepaid,
        boolean canStartSubscription,
        Prepaid prepaid,
        Subscription subscription,
        Instant coverageEndedAt,
        Instant retentionUntil,
        boolean inviteLinkPredatesKick,
        boolean canStartGathering,
        String gatheringStartBlock,
        Instant nextGatheringStartAt,
        Payment payment,
        Video video) {

    /**
     * @param allowed the room takes videos (prepaid only); the upload period still applies
     * @param uploaderCount the caller's videos, out of perUploader, unfinished uploads included
     * @param roomBytesUsed video bytes of the room, unfinished uploads included; 0 limit and
     *     usage when not allowed
     * @param partSize size of every uploaded part but the last one
     */
    public record Video(
            boolean allowed,
            long maxDurationSeconds,
            long maxBytes,
            int perUploader,
            int uploaderCount,
            long roomBytesLimit,
            long roomBytesUsed,
            int partSize) {}

    /** @param photoCount the member's photos in this room */
    public record Member(
            UUID userId, String nickname, String profileColor, Instant joinedAt, int photoCount, boolean isCreator) {}

    /** @param expiresAt when the first of them is deleted */
    public record LockedPhotos(int count, Instant expiresAt) {}

    /**
     * @param at from when the photos are due (the nightly job after it deletes them)
     * @param photoCount how many are due then
     */
    public record PhotoDeletion(Instant at, int photoCount) {}

    /**
     * @param uploadFrom uploads are accepted from here
     * @param uploadUntil until just before this
     * @param canChangeEventDate the caller may move the event now
     * @param photoCount photos of the room, out of maxPhotos
     * @param myPhotoCount the caller's photos, out of maxPhotosPerUploader
     */
    public record Prepaid(
            String tier,
            LocalDate eventDate,
            Instant uploadFrom,
            Instant uploadUntil,
            Instant keepUntil,
            UUID eventGatheringId,
            boolean canChangeEventDate,
            int photoCount,
            int maxPhotos,
            int myPhotoCount,
            int maxPhotosPerUploader) {}

    /**
     * @param currentPeriodEnd end of the paid period
     * @param cancelRequestedAt when the payer cancelled; null while it renews
     * @param paidByMe the caller pays it and may cancel it
     */
    public record Subscription(Instant currentPeriodEnd, Instant cancelRequestedAt, boolean paidByMe) {}
}
