package com.sharecamera.gathering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Gathering fields plus the limit state, as one flat JSON object.
 *
 * @param photoLimit the free limit that applies to new uploads of this gathering; null only
 *     when the room is prepaid or subscribed, or the gathering is exempt (the room's first gathering)
 * @param limitWarningAt photo count from which the "한도 임박" banner is shown; null when
 *     photoLimit is null
 * @param visibleCount photos that are not locked
 * @param lockedCount photos over the limit
 * @param importDeadline when uploads into the closed gathering stop being accepted; null
 *     while the gathering is open
 * @param uploaderCounts ready photos per uploader as the caller's album shows them: photos
 *     of users the caller blocked are left out
 */
public record GatheringDetailResponse(
        UUID id,
        UUID roomId,
        int number,
        String name,
        String status,
        Instant startedAt,
        Instant endedAt,
        int photoCount,
        Integer photoLimit,
        Integer limitWarningAt,
        int visibleCount,
        int lockedCount,
        boolean limitExempt,
        Instant importDeadline,
        List<UploaderCount> uploaderCounts) {

    /**
     * @param nickname null for someone who withdrew
     * @param isCreator this person made the room
     */
    public record UploaderCount(
            UUID userId, String nickname, String profileColor, int count, boolean isCreator) {}
}
