package com.sharecamera.admin;

import com.sharecamera.auth.ProviderUnlinkService;
import com.sharecamera.auth.SessionService;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.config.AppProperties;
import com.sharecamera.payment.Payment;
import com.sharecamera.payment.PaymentService;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.room.RoomDeletionService;
import com.sharecamera.user.UserService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Everything the operator can change. Nothing here has its own way of removing photos, ending
 * plans or withdrawing people: it calls the paths the participants use and writes the audit row.
 */
@Service
public class AdminActions {

    private static final int REASON_MAX_LENGTH = 200;
    private static final int NOTE_MAX_LENGTH = 500;

    public record Removed(int removed) {}

    public record RoomDeleted(UUID roomId, boolean deleted) {}

    public record UserDeleted(UUID userId, boolean alreadyDeleted, int removedPhotos) {}

    public record SessionsRevoked(int revoked) {}

    public record ReportResolved(UUID reportId, String status) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final OperatorAudit audit;
    private final PhotoRemover remover;
    private final RoomDeletionService roomDeletion;
    private final UserService userService;
    private final ProviderUnlinkService unlinkService;
    private final SessionService sessions;
    private final PaymentService paymentService;
    private final int batchSize;

    public AdminActions(
            JdbcClient jdbc,
            TransactionTemplate tx,
            OperatorAudit audit,
            PhotoRemover remover,
            RoomDeletionService roomDeletion,
            UserService userService,
            ProviderUnlinkService unlinkService,
            SessionService sessions,
            PaymentService paymentService,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.audit = audit;
        this.remover = remover;
        this.roomDeletion = roomDeletion;
        this.userService = userService;
        this.unlinkService = unlinkService;
        this.sessions = sessions;
        this.paymentService = paymentService;
        this.batchSize = properties.moderation().removalBatchSize();
    }

    public Removed removePhoto(UUID photoId, String rawReason) {
        String reason = reason(rawReason);
        return tx.execute(status -> {
            requireRow("SELECT id FROM photos WHERE id = :id", photoId, "사진을 찾을 수 없어요.");
            int removed = remover.removeByOperator(List.of(photoId), null, null, Db.now());
            audit.record("photo.remove", "photo", photoId, Map.of("removed", removed, "reason", reason));
            return new Removed(removed);
        });
    }

    /**
     * Every photo one person has, in one room or (roomId null) everywhere, a batch per
     * transaction. A call that was cut off can simply be made again.
     */
    public Removed removePhotosOf(UUID userId, UUID roomId) {
        requireRow("SELECT id FROM users WHERE id = :id", userId, "사용자를 찾을 수 없어요.");
        if (roomId != null) {
            requireRow("SELECT id FROM rooms WHERE id = :id", roomId, "방을 찾을 수 없어요.");
        }
        List<UUID> ids = jdbc.sql("""
                        SELECT id FROM photos
                         WHERE uploader_id = :userId AND status <> 'removed'
                           AND (CAST(:roomId AS uuid) IS NULL OR room_id = :roomId)
                         ORDER BY gathering_id, id
                        """)
                .param("userId", userId)
                .param("roomId", roomId, java.sql.Types.OTHER)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("removed", 0);
        if (roomId != null) {
            detail.put("roomId", roomId);
        }
        // On record before the first file is queued.
        UUID auditId = tx.execute(status -> audit.record("user.remove_photos", "user", userId, detail));
        int removed = 0;
        for (int from = 0; from < ids.size(); from += batchSize) {
            List<UUID> batch = ids.subList(from, Math.min(ids.size(), from + batchSize));
            removed += tx.execute(status -> {
                int count = remover.removeByOperator(batch, userId, roomId, Db.now());
                audit.addRemoved(auditId, count);
                return count;
            });
        }
        return new Removed(removed);
    }

    public RoomDeleted deleteRoom(UUID roomId) {
        roomDeletion.deleteByOperator(roomId, () -> audit.record("room.delete", "room", roomId, Map.of()));
        return new RoomDeleted(roomId, true);
    }

    /** The withdrawal ("탈퇴"), for someone who asked for deletion but cannot get in any more. */
    public UserDeleted deleteUser(UUID userId) {
        UserDeleted result = tx.execute(status -> {
            boolean deleted = lockUser(userId).equals("deleted");
            int photos = 0;
            if (!deleted) {
                photos = jdbc.sql("SELECT count(*) FROM photos WHERE uploader_id = :id AND status <> 'removed'")
                        .param("id", userId)
                        .query(Integer.class)
                        .single();
                userService.withdraw(userId);
            }
            audit.record(
                    "user.delete", "user", userId, Map.of("alreadyDeleted", deleted, "removedPhotos", photos));
            return new UserDeleted(userId, deleted, photos);
        });
        // After the commit; a provider failure is retried later and never fails this request.
        unlinkService.attemptForUser(userId);
        return result;
    }

    public SessionsRevoked revokeSessions(UUID userId) {
        return tx.execute(status -> {
            // Holds off a rotation in flight, which would otherwise leave its new token alive.
            lockUser(userId);
            int live = jdbc.sql("""
                            SELECT count(DISTINCT session_id) FROM refresh_tokens
                             WHERE user_id = :id AND revoked_at IS NULL AND expires_at > :now
                            """)
                    .param("id", userId)
                    .param("now", Db.ts(Db.now()))
                    .query(Integer.class)
                    .single();
            sessions.revokeAll(userId);
            audit.record("user.sessions_revoke", "user", userId, Map.of("revoked", live));
            return new SessionsRevoked(live);
        });
    }

    public ReportResolved resolveReport(UUID reportId, String rawNote) {
        String note = Texts.requireText(rawNote, NOTE_MAX_LENGTH, "note를 1~" + NOTE_MAX_LENGTH + "자로 적어 주세요.");
        return tx.execute(status -> {
            int changed = jdbc.sql("""
                            UPDATE reports SET status = 'resolved', resolved_at = :now, resolution_note = :note
                             WHERE id = :id AND status = 'open'
                            """)
                    .param("now", Db.ts(Db.now()))
                    .param("note", note)
                    .param("id", reportId)
                    .update();
            if (changed == 0) {
                requireRow("SELECT id FROM reports WHERE id = :id", reportId, "신고를 찾을 수 없어요.");
            }
            // The note stays on the report; the trail holds no free text of it.
            audit.record("report.resolve", "report", reportId, Map.of("changed", changed > 0));
            return new ReportResolved(reportId, "resolved");
        });
    }

    public Payment refund(UUID paymentId, boolean force, String rawReason) {
        String reason = reason(rawReason);
        return tx.execute(status -> {
            PaymentService.Refunded result = paymentService.refundByOperator(paymentId, force, Db.now());
            audit.record(
                    "payment.refund",
                    "payment",
                    paymentId,
                    Map.of(
                            "forced", force,
                            "changed", result.changed(),
                            "planEnded", result.planEnded(),
                            "roomId", result.payment().roomId(),
                            "amount", result.payment().amount(),
                            "reason", reason));
            return result.payment();
        });
    }

    private static String reason(String raw) {
        return Texts.requireText(raw, REASON_MAX_LENGTH, "reason을 1~" + REASON_MAX_LENGTH + "자로 적어 주세요.");
    }

    /** @return the user's status */
    private String lockUser(UUID userId) {
        return jdbc.sql("SELECT status FROM users WHERE id = :id FOR NO KEY UPDATE")
                .param("id", userId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "사용자를 찾을 수 없어요."));
    }

    private void requireRow(String sql, UUID id, String message) {
        if (jdbc.sql(sql).param("id", id).query().listOfRows().isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, message);
        }
    }
}
