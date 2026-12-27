package com.sharecamera.report;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.report.OperatorNotifier.ReportNotice;
import com.sharecamera.room.RoomService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final int REASON_MAX_LENGTH = 500;

    private record Target(UUID roomId, UUID uploaderId) {}

    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final OperatorNotifier operatorNotifier;
    private final RateLimiter rateLimiter;

    public ReportService(
            JdbcClient jdbc, RoomService roomService, OperatorNotifier operatorNotifier, RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.operatorNotifier = operatorNotifier;
    }

    /** Stores the report, then notifies the operator. A failed notification does not lose the report. */
    public void report(UUID reporterId, UUID photoId, String reason) {
        rateLimiter.report(reporterId);
        String text = Texts.requireText(reason, REASON_MAX_LENGTH, "신고 사유를 1~" + REASON_MAX_LENGTH + "자로 입력해 주세요.");
        if (photoId == null) {
            throw new ApiException(ErrorCode.VALIDATION, "신고할 사진을 골라 주세요.");
        }
        jdbc.sql("SELECT room_id FROM photos WHERE id = :id")
                .param("id", photoId)
                .query((rs, n) -> Db.uuid(rs, "room_id"))
                .optional()
                .ifPresent(roomId -> roomService.requireNotDeleted(roomId, reporterId));
        Target target = jdbc.sql("SELECT room_id, uploader_id FROM photos WHERE id = :id AND status = 'ready'")
                .param("id", photoId)
                .query((rs, n) -> new Target(Db.uuid(rs, "room_id"), Db.uuid(rs, "uploader_id")))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "사진을 찾을 수 없어요."));
        roomService.requireMember(target.roomId(), reporterId);

        UUID reportId = UuidV7.generate();
        jdbc.sql("""
                        INSERT INTO reports (id, reporter_id, photo_id, target_user_id, reason, status, created_at)
                        VALUES (:id, :reporterId, :photoId, :targetUserId, :reason, 'open', :now)
                        """)
                .param("id", reportId)
                .param("reporterId", reporterId)
                .param("photoId", photoId)
                .param("targetUserId", target.uploaderId())
                .param("reason", text)
                .param("now", Db.ts(Db.now()))
                .update();

        try {
            operatorNotifier.reportReceived(
                    new ReportNotice(reportId, photoId, reporterId, target.uploaderId(), text));
        } catch (RuntimeException e) {
            // The report is stored; an operator can still find it in the table.
            log.error("Operator notification for report {} failed: {}", reportId, e.getClass().getSimpleName());
        }
    }
}
