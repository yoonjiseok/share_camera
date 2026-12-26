package com.sharecamera.photo;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.room.RoomService;
import com.sharecamera.storage.PhotoStorage;
import com.sharecamera.user.UserService;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Photo upload flow, album listing, hearts and removal (CLAUDE.md "사진이 올라가는 순서").
 * Limit and lock are decided here, on the server, at upload completion; counts sent by the
 * browser are never used.
 */
@Service
public class PhotoService {

    public record StartUploadRequest(
            String contentHash,
            Long byteSize,
            Integer width,
            Integer height,
            String mimeType,
            Instant takenAt,
            String source) {}

    public record Uploads(String originalUrl, String thumbUrl, String previewUrl) {}

    /** {@code uploads} is null when this uploader's photo with the same hash is already ready. */
    public record UploadStartResponse(PhotoResponse photo, Uploads uploads) {}

    public record PhotoListResponse(List<PhotoResponse> photos, String nextCursor) {}

    public record OriginalUrlResponse(String url, Instant expiresAt) {}

    public record HeartResponse(int heartCount, boolean hearted) {}

    private record PhotoRow(
            UUID id,
            UUID gatheringId,
            UUID roomId,
            UUID uploaderId,
            String status,
            String source,
            int width,
            int height,
            Instant takenAt,
            Instant uploadedAt,
            boolean locked,
            Instant lockExpiresAt,
            int heartCount,
            boolean hearted,
            String originalKey,
            String thumbKey,
            String previewKey) {

        static PhotoRow fromRow(ResultSet rs, int rowNum) throws SQLException {
            return new PhotoRow(
                    Db.uuid(rs, "id"),
                    Db.uuid(rs, "gathering_id"),
                    Db.uuid(rs, "room_id"),
                    Db.uuid(rs, "uploader_id"),
                    rs.getString("status"),
                    rs.getString("source"),
                    rs.getInt("width"),
                    rs.getInt("height"),
                    Db.instant(rs, "taken_at"),
                    Db.instant(rs, "uploaded_at"),
                    rs.getBoolean("locked"),
                    Db.instant(rs, "lock_expires_at"),
                    rs.getInt("heart_count"),
                    rs.getBoolean("hearted"),
                    rs.getString("original_key"),
                    rs.getString("thumb_key"),
                    rs.getString("preview_key"));
        }

        boolean ready() {
            return status.equals("ready");
        }

        boolean lockedFor(UUID viewerId) {
            return locked && !uploaderId.equals(viewerId);
        }
    }

    private record GatheringRow(
            UUID id, UUID roomId, String status, boolean limitExempt, boolean event, Instant endedAt) {}

    private static final String PHOTO_SELECT = """
            SELECT p.id, p.gathering_id, p.room_id, p.uploader_id, p.status, p.source, p.width, p.height,
                   p.taken_at, p.uploaded_at, p.locked, p.lock_expires_at, p.heart_count,
                   p.original_key, p.thumb_key, p.preview_key,
                   EXISTS (SELECT 1 FROM hearts h WHERE h.photo_id = p.id AND h.user_id = :viewerId) AS hearted
              FROM photos p
            """;

    private static final Pattern CONTENT_HASH = Pattern.compile("^[A-Za-z0-9+/=_-]{16,128}$");
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;
    private static final String SORT_RECENT = "recent";
    private static final String SORT_HEARTS = "hearts";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final RoomService roomService;
    private final UserService userService;
    private final RoomPlans plans;
    private final PhotoStorage storage;
    private final PhotoRemover remover;
    private final RateLimiter rateLimiter;
    private final AppProperties.Limit limits;
    private final AppProperties.Storage storageConfig;
    private final AppProperties.Gathering gatheringConfig;
    private final AppProperties.Prepaid prepaidConfig;

    public PhotoService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            RoomService roomService,
            UserService userService,
            RoomPlans plans,
            PhotoStorage storage,
            PhotoRemover remover,
            RateLimiter rateLimiter,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.roomService = roomService;
        this.userService = userService;
        this.plans = plans;
        this.storage = storage;
        this.remover = remover;
        this.rateLimiter = rateLimiter;
        this.limits = properties.limit();
        this.storageConfig = properties.storage();
        this.gatheringConfig = properties.gathering();
        this.prepaidConfig = properties.prepaid();
    }

    /**
     * Upload start (CLAUDE.md "업로드 시작"): returns the uploader's existing row for the same
     * content hash in this gathering, or creates a pending row with three upload addresses.
     */
    public UploadStartResponse start(UUID userId, UUID gatheringId, StartUploadRequest request) {
        rateLimiter.uploadStart(userId);
        validate(request);
        GatheringRow gathering = findGathering(gatheringId);
        roomService.requireMember(gathering.roomId(), userId);
        userService.requireAgeConfirmed(userId);

        // A retry or a resumed upload of a known photo is answered even after the gathering closed.
        Optional<PhotoRow> existing = findLive(gatheringId, userId, request.contentHash());
        Instant now = Db.now();
        RoomPlans.Terms terms = plans.terms(gathering.roomId());
        if (existing.isPresent()) {
            // Nothing is uploaded into a prepaid room outside its period, resumed uploads included.
            if (terms.prepaid() && !existing.get().ready()) {
                RoomPlans.requireUploadPeriod(terms, now);
            }
            return startResponse(existing.get(), userId);
        }

        if (terms.prepaid()) {
            requireEventUpload(gathering, terms, now);
            // Refused early here; the decision that counts is made at completion.
            ErrorCode full = reachedCap(gathering.roomId(), userId);
            if (full != null) {
                throw capReached(full);
            }
        } else {
            requireAcceptingUploads(gathering, now);
        }

        UUID photoId = UuidV7.generate();
        String prefix = "photos/" + gathering.roomId() + "/" + gatheringId + "/" + photoId + "/";
        try {
            jdbc.sql("""
                            INSERT INTO photos (id, gathering_id, room_id, uploader_id, status, source,
                                                original_key, thumb_key, preview_key, content_hash,
                                                byte_size, width, height, mime_type, taken_at, created_at)
                            VALUES (:id, :gatheringId, :roomId, :uploaderId, 'pending', :source,
                                    :originalKey, :thumbKey, :previewKey, :contentHash,
                                    :byteSize, :width, :height, :mimeType, :takenAt, :now)
                            """)
                    .param("id", photoId)
                    .param("gatheringId", gatheringId)
                    .param("roomId", gathering.roomId())
                    .param("uploaderId", userId)
                    .param("source", request.source())
                    .param("originalKey", prefix + "original")
                    .param("thumbKey", prefix + "thumb")
                    .param("previewKey", prefix + "preview")
                    .param("contentHash", request.contentHash())
                    .param("byteSize", request.byteSize())
                    .param("width", request.width())
                    .param("height", request.height())
                    .param("mimeType", request.mimeType())
                    .param("takenAt", Db.ts(request.takenAt()))
                    .param("now", Db.ts(now))
                    .update();
        } catch (DuplicateKeyException e) {
            // The same photo was started twice at once ("찍기" and "고르기"): use the winner's row.
        }
        PhotoRow row = findLive(gatheringId, userId, request.contentHash())
                .orElseThrow(() -> new IllegalStateException("photo row vanished during upload start"));
        return startResponse(row, userId);
    }

    /**
     * Upload completion (CLAUDE.md "업로드 완료"): checks that the three files exist, then
     * decides visible or locked under the gathering's row lock. Idempotent.
     */
    public PhotoResponse complete(UUID userId, UUID photoId) {
        PhotoRow photo = findLivePhoto(photoId, userId);
        if (!photo.uploaderId().equals(userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "내가 올린 사진만 완료할 수 있어요.");
        }
        if (photo.ready()) {
            return toResponse(photo, userId);
        }
        // Someone who left the room meanwhile no longer adds photos to it.
        roomService.requireMember(photo.roomId(), userId);
        RoomPlans.Terms terms = plans.terms(photo.roomId());
        if (terms.prepaid()) {
            RoomPlans.requireUploadPeriod(terms, Db.now());
        }
        // Network calls to the storage happen before the database transaction starts.
        if (!storage.exists(photo.originalKey())
                || !storage.exists(photo.thumbKey())
                || !storage.exists(photo.previewKey())) {
            throw new ApiException(ErrorCode.UPLOAD_INCOMPLETE, "사진 파일이 아직 다 올라오지 않았어요.");
        }

        Instant now = Db.now();
        // A refusal is thrown after the transaction: the clean-up of the refused photo stays.
        Optional<ErrorCode> refused = tx.execute(status -> finish(photo, now));
        if (refused != null && refused.isPresent()) {
            throw capReached(refused.get());
        }
        return toResponse(findLivePhoto(photoId, userId), userId);
    }

    /** @return why the photo was refused and taken out; empty when it became ready */
    private Optional<ErrorCode> finish(PhotoRow photo, Instant now) {
        // Room before gathering, as everywhere. The plan cannot change, and the room-wide cap
        // cannot be passed by two photos, while this is held.
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", photo.roomId())
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        RoomPlans.Terms terms = plans.terms(photo.roomId());
        // Without this lock two uploads finishing together at 99 photos could both be judged the 100th.
        GatheringRow gathering = jdbc.sql("""
                        SELECT id, room_id, status, limit_exempt, is_event, ended_at FROM gatherings
                         WHERE id = :id FOR UPDATE
                        """)
                .param("id", photo.gatheringId())
                .query(PhotoService::mapGathering)
                .single();
        String status = jdbc.sql("SELECT status FROM photos WHERE id = :id FOR UPDATE")
                .param("id", photo.id())
                .query(String.class)
                .optional()
                .orElse("removed");
        if (status.equals("removed")) {
            throw photoNotFound();
        }
        if (status.equals("ready")) {
            // A concurrent completion of the same photo won.
            return Optional.empty();
        }

        if (terms.prepaid()) {
            ErrorCode full = reachedCap(photo.roomId(), photo.uploaderId());
            if (full != null) {
                remover.removeRefused(photo.id(), photo.uploaderId(), now);
                return Optional.of(full);
            }
        }

        // Photos that were not taken out; locked ones count, pending ones do not exist for the room yet.
        int count = jdbc.sql("SELECT count(*) FROM photos WHERE gathering_id = :gatheringId AND status = 'ready'")
                .param("gatheringId", gathering.id())
                .query(Integer.class)
                .single();
        boolean limitApplies = terms.free() && !gathering.limitExempt();
        boolean locked = limitApplies && count >= limits.freePhotosPerGathering();

        jdbc.sql("""
                        UPDATE photos
                           SET status = 'ready', uploaded_at = :now, locked = :locked, lock_expires_at = :lockExpiresAt
                         WHERE id = :id
                        """)
                .param("now", Db.ts(now))
                .param("locked", locked)
                .param(
                        "lockExpiresAt",
                        locked ? Db.ts(now.plus(limits.lockedRetention())) : null,
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("id", photo.id())
                .update();
        // Photos uploaded after the gathering closed do not move its last-activity time.
        jdbc.sql("""
                        UPDATE gatherings
                           SET photo_count = :count,
                               last_photo_at = CASE WHEN status = 'open' THEN :now ELSE last_photo_at END
                         WHERE id = :id
                        """)
                .param("count", count + 1)
                .param("now", Db.ts(now))
                .param("id", gathering.id())
                .update();
        return Optional.empty();
    }

    /** A prepaid room's safety cap that is reached, counting the photos that were not taken out; or null. */
    private ErrorCode reachedCap(UUID roomId, UUID uploaderId) {
        record Counts(int room, int mine) {}
        Counts counts = jdbc.sql("""
                        SELECT count(*) AS room, count(*) FILTER (WHERE uploader_id = :uploaderId) AS mine
                          FROM photos WHERE room_id = :roomId AND status = 'ready'
                        """)
                .param("uploaderId", uploaderId)
                .param("roomId", roomId)
                .query((rs, n) -> new Counts(rs.getInt("room"), rs.getInt("mine")))
                .single();
        if (counts.mine() >= prepaidConfig.maxPhotosPerUploader()) {
            return ErrorCode.UPLOADER_PHOTO_CAP;
        }
        return counts.room() >= prepaidConfig.maxPhotos() ? ErrorCode.ROOM_PHOTO_CAP : null;
    }

    private ApiException capReached(ErrorCode code) {
        return new ApiException(
                code,
                code == ErrorCode.UPLOADER_PHOTO_CAP
                        ? "한 사람이 올릴 수 있는 " + prepaidConfig.maxPhotosPerUploader() + "장을 모두 올렸어요."
                        : "이 방에 담을 수 있는 " + prepaidConfig.maxPhotos() + "장이 모두 찼어요.");
    }

    /** A prepaid room takes uploads during its period, into its event gathering only. */
    private void requireEventUpload(GatheringRow gathering, RoomPlans.Terms terms, Instant now) {
        RoomPlans.requireUploadPeriod(terms, now);
        if (!gathering.event()) {
            throw new ApiException(ErrorCode.GATHERING_CLOSED, "끝난 모임에는 사진을 올릴 수 없어요.");
        }
    }

    /** Ready photos of a gathering, hiding photos of users the viewer blocked. */
    @Transactional(readOnly = true)
    public PhotoListResponse list(
            UUID userId, UUID gatheringId, UUID uploaderId, String sort, String cursor, Integer limit) {
        GatheringRow gathering = findGathering(gatheringId);
        roomService.requireMember(gathering.roomId(), userId);

        String order = sort == null || sort.isBlank() ? SORT_RECENT : sort;
        if (!order.equals(SORT_RECENT) && !order.equals(SORT_HEARTS)) {
            throw new ApiException(ErrorCode.VALIDATION, "정렬 방식이 올바르지 않아요.");
        }
        int pageSize = limit == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(limit, MAX_PAGE_SIZE));
        boolean byHearts = order.equals(SORT_HEARTS);

        StringBuilder sql = new StringBuilder(PHOTO_SELECT).append("""
                 WHERE p.gathering_id = :gatheringId AND p.status = 'ready'
                   AND NOT EXISTS (SELECT 1 FROM blocks b
                                    WHERE b.blocker_id = :viewerId AND b.blocked_id = p.uploader_id)
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("viewerId", userId);
        params.put("gatheringId", gatheringId);
        params.put("limit", pageSize + 1);
        if (uploaderId != null) {
            sql.append(" AND p.uploader_id = :uploaderId\n");
            params.put("uploaderId", uploaderId);
        }
        if (cursor != null && !cursor.isBlank()) {
            Cursor position = Cursor.decode(cursor, byHearts);
            params.put("cursorAt", Db.ts(position.uploadedAt()));
            params.put("cursorId", position.id());
            if (byHearts) {
                sql.append(" AND (p.heart_count, p.uploaded_at, p.id)"
                        + " < (:cursorHearts, CAST(:cursorAt AS timestamptz), CAST(:cursorId AS uuid))\n");
                params.put("cursorHearts", position.heartCount());
            } else {
                sql.append(" AND (p.uploaded_at, p.id) < (CAST(:cursorAt AS timestamptz), CAST(:cursorId AS uuid))\n");
            }
        }
        sql.append(byHearts
                ? " ORDER BY p.heart_count DESC, p.uploaded_at DESC, p.id DESC"
                : " ORDER BY p.uploaded_at DESC, p.id DESC");
        sql.append(" LIMIT :limit");

        List<PhotoRow> rows = jdbc.sql(sql.toString()).params(params).query(PhotoRow::fromRow).list();
        String nextCursor = null;
        if (rows.size() > pageSize) {
            rows = rows.subList(0, pageSize);
            PhotoRow last = rows.get(rows.size() - 1);
            nextCursor = new Cursor(last.heartCount(), last.uploadedAt(), last.id()).encode(byHearts);
        }
        List<PhotoResponse> photos = new ArrayList<>(rows.size());
        for (PhotoRow row : rows) {
            photos.add(toResponse(row, userId));
        }
        return new PhotoListResponse(photos, nextCursor);
    }

    /** Address of the original file, for downloading. */
    public OriginalUrlResponse originalUrl(UUID userId, UUID photoId) {
        PhotoRow photo = requireReadyForMember(photoId, userId);
        Instant expiresAt = Instant.now().plus(storageConfig.originalUrlTtl());
        return new OriginalUrlResponse(
                storage.presignDownload(photo.originalKey(), storageConfig.originalUrlTtl()), expiresAt);
    }

    /** One heart per person per photo; setting or clearing it twice changes nothing. */
    @Transactional
    public HeartResponse setHeart(UUID userId, UUID photoId, boolean hearted) {
        requireReadyForMember(photoId, userId);
        int changed;
        if (hearted) {
            changed = jdbc.sql("""
                            INSERT INTO hearts (photo_id, user_id, created_at) VALUES (:photoId, :userId, :now)
                            ON CONFLICT (photo_id, user_id) DO NOTHING
                            """)
                    .param("photoId", photoId)
                    .param("userId", userId)
                    .param("now", Db.ts(Db.now()))
                    .update();
        } else {
            changed = jdbc.sql("DELETE FROM hearts WHERE photo_id = :photoId AND user_id = :userId")
                    .param("photoId", photoId)
                    .param("userId", userId)
                    .update();
        }
        if (changed == 1) {
            jdbc.sql("UPDATE photos SET heart_count = heart_count + :delta WHERE id = :id")
                    .param("delta", hearted ? 1 : -1)
                    .param("id", photoId)
                    .update();
        }
        int heartCount = jdbc.sql("SELECT heart_count FROM photos WHERE id = :id")
                .param("id", photoId)
                .query(Integer.class)
                .single();
        return new HeartResponse(heartCount, hearted);
    }

    /** "내 사진 빼기": only the uploader; the photo disappears for everyone and its files are queued for deletion. */
    public void remove(UUID userId, UUID photoId) {
        PhotoRow photo = findLivePhoto(photoId, userId);
        if (!photo.uploaderId().equals(userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "내가 올린 사진만 뺄 수 있어요.");
        }
        remover.removeByUploader(photoId, userId, Db.now());
    }

    /** A ready photo in a room the viewer is in, and not locked for the viewer. */
    private PhotoRow requireReadyForMember(UUID photoId, UUID userId) {
        PhotoRow photo = findLivePhoto(photoId, userId);
        if (!photo.ready()) {
            throw photoNotFound();
        }
        roomService.requireMember(photo.roomId(), userId);
        if (photo.lockedFor(userId)) {
            throw new ApiException(ErrorCode.PHOTO_LOCKED, "잠긴 사진이에요. 방을 결제하면 볼 수 있어요.");
        }
        return photo;
    }

    /**
     * CLAUDE.md "사진이 올라가는 순서": uploads are accepted while the gathering is open and for
     * the upload window after it ended. When the photo was taken plays no part.
     */
    private void requireAcceptingUploads(GatheringRow gathering, Instant now) {
        if (gathering.status().equals("open")) {
            return;
        }
        if (gathering.endedAt() == null || !now.isBefore(gathering.endedAt().plus(gatheringConfig.importWindow()))) {
            throw new ApiException(ErrorCode.GATHERING_CLOSED, "끝난 모임에는 사진을 올릴 수 없어요.");
        }
    }

    private static void validate(StartUploadRequest request) {
        boolean valid = request != null
                && request.contentHash() != null
                && CONTENT_HASH.matcher(request.contentHash()).matches()
                && request.byteSize() != null
                && request.byteSize() > 0
                && request.width() != null
                && request.width() > 0
                && request.height() != null
                && request.height() > 0
                && request.mimeType() != null
                && request.mimeType().startsWith("image/")
                && request.mimeType().length() <= 100
                && request.takenAt() != null
                && ("camera".equals(request.source()) || "picker".equals(request.source()));
        if (!valid) {
            throw new ApiException(ErrorCode.VALIDATION, "사진 정보가 올바르지 않아요.");
        }
    }

    private UploadStartResponse startResponse(PhotoRow row, UUID userId) {
        Uploads uploads = row.ready()
                ? null
                : new Uploads(
                        storage.presignUpload(row.originalKey()),
                        storage.presignUpload(row.thumbKey()),
                        storage.presignUpload(row.previewKey()));
        return new UploadStartResponse(toResponse(row, userId), uploads);
    }

    private PhotoResponse toResponse(PhotoRow row, UUID viewerId) {
        boolean viewable = row.ready() && !row.lockedFor(viewerId);
        return new PhotoResponse(
                row.id(),
                row.gatheringId(),
                row.uploaderId(),
                row.status(),
                row.source(),
                row.width(),
                row.height(),
                row.takenAt(),
                row.uploadedAt(),
                row.locked(),
                row.lockExpiresAt(),
                row.heartCount(),
                row.hearted(),
                row.uploaderId().equals(viewerId),
                viewable ? storage.presignDownload(row.thumbKey(), storageConfig.viewUrlTtl()) : null,
                viewable ? storage.presignDownload(row.previewKey(), storageConfig.viewUrlTtl()) : null);
    }

    private Optional<PhotoRow> findLive(UUID gatheringId, UUID uploaderId, String contentHash) {
        return jdbc.sql(PHOTO_SELECT + """
                         WHERE p.gathering_id = :gatheringId AND p.uploader_id = :viewerId
                           AND p.content_hash = :contentHash AND p.status <> 'removed'
                        """)
                .param("viewerId", uploaderId)
                .param("gatheringId", gatheringId)
                .param("contentHash", contentHash)
                .query(PhotoRow::fromRow)
                .optional();
    }

    /** A pending or ready photo; removed photos do not exist for the API. */
    private PhotoRow findLivePhoto(UUID photoId, UUID viewerId) {
        return jdbc.sql(PHOTO_SELECT + " WHERE p.id = :id AND p.status <> 'removed'")
                .param("viewerId", viewerId)
                .param("id", photoId)
                .query(PhotoRow::fromRow)
                .optional()
                .orElseThrow(PhotoService::photoNotFound);
    }

    private GatheringRow findGathering(UUID gatheringId) {
        return jdbc.sql("SELECT id, room_id, status, limit_exempt, is_event, ended_at FROM gatherings WHERE id = :id")
                .param("id", gatheringId)
                .query(PhotoService::mapGathering)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "모임을 찾을 수 없어요."));
    }

    private static GatheringRow mapGathering(ResultSet rs, int rowNum) throws SQLException {
        return new GatheringRow(
                Db.uuid(rs, "id"),
                Db.uuid(rs, "room_id"),
                rs.getString("status"),
                rs.getBoolean("limit_exempt"),
                rs.getBoolean("is_event"),
                Db.instant(rs, "ended_at"));
    }

    private static ApiException photoNotFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "사진을 찾을 수 없어요.");
    }

    /** Position in a listing: the sort key of the last photo of the previous page. */
    private record Cursor(int heartCount, Instant uploadedAt, UUID id) {

        String encode(boolean byHearts) {
            String raw = (byHearts ? heartCount + "|" : "") + uploadedAt + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String cursor, boolean byHearts) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                if (parts.length != (byHearts ? 3 : 2)) {
                    throw new IllegalArgumentException("unexpected cursor shape");
                }
                int offset = byHearts ? 1 : 0;
                return new Cursor(
                        byHearts ? Integer.parseInt(parts[0]) : 0,
                        Instant.parse(parts[offset]),
                        UUID.fromString(parts[offset + 1]));
            } catch (RuntimeException e) {
                throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
            }
        }
    }
}
