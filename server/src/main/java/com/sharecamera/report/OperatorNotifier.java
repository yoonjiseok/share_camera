package com.sharecamera.report;

import java.util.UUID;

/** Tells the operator about a new report right away (CLAUDE.md: "신고가 오면 운영자에게 바로 알린다"). */
public interface OperatorNotifier {

    record ReportNotice(UUID reportId, UUID photoId, UUID reporterId, UUID targetUserId, String reason) {}

    void reportReceived(ReportNotice notice);
}
