package com.sharecamera.report;

import java.util.UUID;

/**
 * Tells the operator right away about things a person has to look at: a new report
 * (CLAUDE.md: "신고가 오면 운영자에게 바로 알린다") and a provider unlink that was given up.
 * Notices carry internal ids only.
 */
public interface OperatorNotifier {

    record ReportNotice(UUID reportId, UUID photoId, UUID reporterId, UUID targetUserId, String reason) {}

    /** A withdrawn user's provider account could not be unlinked within the retry period. */
    record UnlinkNotice(UUID unlinkId, UUID userId, String provider, int attempts) {}

    void reportReceived(ReportNotice notice);

    void unlinkGaveUp(UnlinkNotice notice);
}
