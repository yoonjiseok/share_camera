package com.sharecamera.admin;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import com.sharecamera.payment.Payments;
import com.sharecamera.storage.PhotoStorage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** What the operator can look at. Never a login identifier or a token. */
@Service
public class AdminQueries {

    private static final int MAX_ROOMS = 50;
    private static final int DEFAULT_REPORTS = 20;
    private static final int MAX_REPORTS = 100;

    public record RoomSummary(UUID id, String name, String plan, Instant createdAt, Instant deletedAt) {}

    public record RoomList(List<RoomSummary> rooms) {}

    public record Person(UUID id, String nickname) {}

    public record OpenGathering(UUID id, String name, Instant startedAt, int photoCount) {}

    public record Subscription(
            String status, UUID payerId, Instant currentPeriodEnd, Instant cancelRequestedAt) {}

    public record Member(
            UUID userId, String nickname, Instant joinedAt, Instant leftAt, Instant kickedAt, int photoCount) {}

    public record RoomView(
            UUID id,
            String name,
            String plan,
            String tier,
            Instant createdAt,
            Person creator,
            int memberCount,
            int photoCount,
            int videoCount,
            long bytesStored,
            OpenGathering openGathering,
            Instant deletedAt,
            List<Payments.Listed> payments,
            Subscription subscription,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Member> members) {}

    public record Membership(
            UUID roomId,
            String name,
            boolean creator,
            Instant joinedAt,
            Instant leftAt,
            Instant kickedAt,
            Instant roomDeletedAt) {}

    public record UserView(
            UUID id,
            String nickname,
            String status,
            Instant createdAt,
            Instant deletedAt,
            boolean hasKakao,
            List<Membership> rooms,
            int photoCount,
            int liveSessionCount) {}

    public record PhotoView(
            UUID id,
            String status,
            String mediaType,
            UUID roomId,
            UUID gatheringId,
            Person uploader,
            long byteSize,
            int width,
            int height,
            String mimeType,
            boolean locked,
            Instant createdAt,
            Instant uploadedAt,
            Instant removedAt,
            UUID removedBy,
            @JsonInclude(JsonInclude.Include.NON_NULL) String previewUrl,
            @JsonInclude(JsonInclude.Include.NON_NULL) String originalUrl) {}

    public record Report(
            UUID id,
            String status,
            String reason,
            Instant createdAt,
            UUID reporterId,
            UUID photoId,
            UUID targetUserId,
            UUID roomId,
            String photoStatus,
            Instant resolvedAt,
            String resolutionNote) {}

    public record ReportPage(List<Report> reports, String nextCursor) {}

    public record ReadyBytes(long photo, long video) {}

    public record PendingDeletions(int count, Instant oldestDueAt) {}

    public record Stats(
            Map<String, Long> rooms,
            Map<String, Long> users,
            Map<String, Long> photos,
            ReadyBytes readyBytes,
            PendingDeletions pendingDeletions,
            int openReports) {}

    private final JdbcClient jdbc;
    private final Payments payments;
    private final PhotoStorage storage;
    private final AppProperties.Storage storageConfig;

    public AdminQueries(JdbcClient jdbc, Payments payments, PhotoStorage storage, AppProperties properties) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.storage = storage;
        this.storageConfig = properties.storage();
    }

    /** By room id, by invite code (also a dead one), or by a part of the name; deleted rooms too. */
    public RoomList findRooms(String query) {
        if (query == null || query.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "query를 넣어 주세요.");
        }
        String text = query.strip();
        String like = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return new RoomList(jdbc.sql("""
                        SELECT r.id, r.name, r.plan, r.created_at, r.deleted_at FROM rooms r
                         WHERE r.id = CAST(:id AS uuid)
                            OR r.name ILIKE :like
                            OR EXISTS (SELECT 1 FROM invites i WHERE i.room_id = r.id AND i.code = :code)
                         ORDER BY r.created_at DESC, r.id DESC
                         LIMIT :limit
                        """)
                .param("id", asUuid(text), java.sql.Types.OTHER)
                .param("like", like)
                .param("code", text)
                .param("limit", MAX_ROOMS)
                .query((rs, n) -> new RoomSummary(
                        Db.uuid(rs, "id"),
                        rs.getString("name"),
                        rs.getString("plan"),
                        Db.instant(rs, "created_at"),
                        Db.instant(rs, "deleted_at")))
                .list());
    }

    public RoomView room(UUID roomId, boolean withMembers) {
        OpenGathering open = jdbc.sql("""
                        SELECT id, name, started_at, photo_count FROM gatherings
                         WHERE room_id = :id AND status = 'open'
                        """)
                .param("id", roomId)
                .query((rs, n) -> new OpenGathering(
                        Db.uuid(rs, "id"),
                        rs.getString("name"),
                        Db.instant(rs, "started_at"),
                        rs.getInt("photo_count")))
                .optional()
                .orElse(null);
        Subscription subscription = jdbc.sql("""
                        SELECT status, payer_id, current_period_end, cancel_requested_at FROM subscriptions
                         WHERE room_id = :id
                         ORDER BY created_at DESC, id DESC LIMIT 1
                        """)
                .param("id", roomId)
                .query((rs, n) -> new Subscription(
                        rs.getString("status"),
                        Db.uuid(rs, "payer_id"),
                        Db.instant(rs, "current_period_end"),
                        Db.instant(rs, "cancel_requested_at")))
                .optional()
                .orElse(null);
        List<Payments.Listed> paid = payments.list(roomId, null, Db.now());
        List<Member> members = withMembers ? members(roomId) : null;
        return jdbc.sql("""
                        SELECT r.id, r.name, r.plan, r.prepaid_tier, r.created_at, r.deleted_at,
                               u.id AS creator_id, u.nickname AS creator_nickname,
                               (SELECT count(*) FROM room_members m
                                 WHERE m.room_id = r.id AND m.left_at IS NULL) AS member_count,
                               s.photo_count, s.video_count, s.bytes
                          FROM rooms r
                          JOIN users u ON u.id = r.created_by
                          CROSS JOIN LATERAL (
                               SELECT count(*) FILTER (WHERE p.media_type = 'photo') AS photo_count,
                                      count(*) FILTER (WHERE p.media_type = 'video') AS video_count,
                                      COALESCE(sum(p.byte_size), 0) AS bytes
                                 FROM photos p WHERE p.room_id = r.id AND p.status = 'ready') s
                         WHERE r.id = :id
                        """)
                .param("id", roomId)
                .query((rs, n) -> new RoomView(
                        Db.uuid(rs, "id"),
                        rs.getString("name"),
                        rs.getString("plan"),
                        rs.getString("prepaid_tier"),
                        Db.instant(rs, "created_at"),
                        new Person(Db.uuid(rs, "creator_id"), rs.getString("creator_nickname")),
                        rs.getInt("member_count"),
                        rs.getInt("photo_count"),
                        rs.getInt("video_count"),
                        rs.getLong("bytes"),
                        open,
                        Db.instant(rs, "deleted_at"),
                        paid,
                        subscription,
                        members))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "방을 찾을 수 없어요."));
    }

    /** Everyone who is or was in the room: how a guest who asks for something is found. */
    private List<Member> members(UUID roomId) {
        return jdbc.sql("""
                        SELECT u.id, u.nickname, m.joined_at, m.left_at, m.kicked_at,
                               (SELECT count(*) FROM photos p
                                 WHERE p.room_id = m.room_id AND p.uploader_id = u.id AND p.status = 'ready')
                                   AS photo_count
                          FROM room_members m JOIN users u ON u.id = m.user_id
                         WHERE m.room_id = :id
                         ORDER BY m.joined_at, u.id
                        """)
                .param("id", roomId)
                .query((rs, n) -> new Member(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        Db.instant(rs, "joined_at"),
                        Db.instant(rs, "left_at"),
                        Db.instant(rs, "kicked_at"),
                        rs.getInt("photo_count")))
                .list();
    }

    public UserView user(UUID userId) {
        List<Membership> rooms = jdbc.sql("""
                        SELECT r.id, r.name, r.created_by = m.user_id AS creator, m.joined_at, m.left_at,
                               m.kicked_at, r.deleted_at
                          FROM room_members m JOIN rooms r ON r.id = m.room_id
                         WHERE m.user_id = :id
                         ORDER BY m.joined_at, r.id
                        """)
                .param("id", userId)
                .query((rs, n) -> new Membership(
                        Db.uuid(rs, "id"),
                        rs.getString("name"),
                        rs.getBoolean("creator"),
                        Db.instant(rs, "joined_at"),
                        Db.instant(rs, "left_at"),
                        Db.instant(rs, "kicked_at"),
                        Db.instant(rs, "deleted_at")))
                .list();
        return jdbc.sql("""
                        SELECT u.id, u.nickname, u.status, u.created_at, u.deleted_at,
                               EXISTS (SELECT 1 FROM auth_identities a WHERE a.user_id = u.id) AS has_kakao,
                               (SELECT count(*) FROM photos p
                                 WHERE p.uploader_id = u.id AND p.status = 'ready') AS photo_count,
                               (SELECT count(DISTINCT t.session_id) FROM refresh_tokens t
                                 WHERE t.user_id = u.id AND t.revoked_at IS NULL AND t.expires_at > :now)
                                   AS sessions
                          FROM users u WHERE u.id = :id
                        """)
                .param("id", userId)
                .param("now", Db.ts(Db.now()))
                .query((rs, n) -> new UserView(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        rs.getString("status"),
                        Db.instant(rs, "created_at"),
                        Db.instant(rs, "deleted_at"),
                        rs.getBoolean("has_kakao"),
                        rooms,
                        rs.getInt("photo_count"),
                        rs.getInt("sessions")))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "사용자를 찾을 수 없어요."));
    }

    /**
     * @param view also make short-lived addresses of the files, so that the operator can look
     *     at reported content. Only for a ready photo. The addresses are never logged.
     */
    public PhotoView photo(UUID photoId, boolean view) {
        return jdbc.sql("""
                        SELECT p.*, u.nickname FROM photos p JOIN users u ON u.id = p.uploader_id
                         WHERE p.id = :id
                        """)
                .param("id", photoId)
                .query((rs, n) -> {
                    boolean addresses = view && rs.getString("status").equals("ready");
                    return new PhotoView(
                            Db.uuid(rs, "id"),
                            rs.getString("status"),
                            rs.getString("media_type"),
                            Db.uuid(rs, "room_id"),
                            Db.uuid(rs, "gathering_id"),
                            new Person(Db.uuid(rs, "uploader_id"), rs.getString("nickname")),
                            rs.getLong("byte_size"),
                            rs.getInt("width"),
                            rs.getInt("height"),
                            rs.getString("mime_type"),
                            rs.getBoolean("locked"),
                            Db.instant(rs, "created_at"),
                            Db.instant(rs, "uploaded_at"),
                            Db.instant(rs, "removed_at"),
                            Db.uuid(rs, "removed_by"),
                            addresses ? address(rs.getString("preview_key")) : null,
                            addresses ? address(rs.getString("original_key")) : null);
                })
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "사진을 찾을 수 없어요."));
    }

    private String address(String key) {
        return storage.presignDownload(key, storageConfig.originalUrlTtl());
    }

    /** Newest first. */
    public ReportPage reports(String status, String cursor, Integer limit) {
        if (!status.equals("open") && !status.equals("resolved")) {
            throw new ApiException(ErrorCode.VALIDATION, "status는 open이나 resolved예요.");
        }
        int pageSize = limit == null ? DEFAULT_REPORTS : Math.max(1, Math.min(limit, MAX_REPORTS));
        StringBuilder sql = new StringBuilder("""
                SELECT r.*, p.room_id, p.status AS photo_status
                  FROM reports r JOIN photos p ON p.id = r.photo_id
                 WHERE r.status = :status
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("status", status);
        params.put("limit", pageSize + 1);
        if (cursor != null && !cursor.isBlank()) {
            String[] parts = decode(cursor);
            sql.append(" AND (r.created_at, r.id) < (CAST(:at AS timestamptz), CAST(:id AS uuid))");
            params.put("at", parts[0]);
            params.put("id", parts[1]);
        }
        sql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT :limit");
        List<Report> reports = new ArrayList<>(jdbc.sql(sql.toString())
                .params(params)
                .query((rs, n) -> new Report(
                        Db.uuid(rs, "id"),
                        rs.getString("status"),
                        rs.getString("reason"),
                        Db.instant(rs, "created_at"),
                        Db.uuid(rs, "reporter_id"),
                        Db.uuid(rs, "photo_id"),
                        Db.uuid(rs, "target_user_id"),
                        Db.uuid(rs, "room_id"),
                        rs.getString("photo_status"),
                        Db.instant(rs, "resolved_at"),
                        rs.getString("resolution_note")))
                .list());
        String nextCursor = null;
        if (reports.size() > pageSize) {
            reports = reports.subList(0, pageSize);
            Report last = reports.get(pageSize - 1);
            nextCursor = Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString((last.createdAt() + "|" + last.id()).getBytes(StandardCharsets.UTF_8));
        }
        return new ReportPage(reports, nextCursor);
    }

    /** Sizes are those of the originals; the reduced copies are not recorded. */
    public Stats stats() {
        ReadyBytes bytes = jdbc.sql("""
                        SELECT COALESCE(sum(byte_size) FILTER (WHERE media_type = 'photo'), 0) AS photo,
                               COALESCE(sum(byte_size) FILTER (WHERE media_type = 'video'), 0) AS video
                          FROM photos WHERE status = 'ready'
                        """)
                .query((rs, n) -> new ReadyBytes(rs.getLong("photo"), rs.getLong("video")))
                .single();
        PendingDeletions deletions = jdbc.sql(
                        "SELECT count(*) AS count, min(due_at) AS oldest FROM storage_deletions WHERE done_at IS NULL")
                .query((rs, n) -> new PendingDeletions(rs.getInt("count"), Db.instant(rs, "oldest")))
                .single();
        return new Stats(
                counts("SELECT CASE WHEN deleted_at IS NULL THEN plan ELSE 'deleted' END, count(*) "
                        + "FROM rooms GROUP BY 1 ORDER BY 1"),
                counts("SELECT status, count(*) FROM users GROUP BY 1 ORDER BY 1"),
                counts("SELECT status, count(*) FROM photos GROUP BY 1 ORDER BY 1"),
                bytes,
                deletions,
                jdbc.sql("SELECT count(*) FROM reports WHERE status = 'open'")
                        .query(Integer.class)
                        .single());
    }

    private Map<String, Long> counts(String sql) {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.sql(sql).query(rs -> {
            counts.put(rs.getString(1), rs.getLong(2));
        });
        return counts;
    }

    private static UUID asUuid(String text) {
        try {
            UUID id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String[] decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
            Instant.parse(parts[0]);
            UUID.fromString(parts[1]);
            return parts;
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
        }
    }
}
