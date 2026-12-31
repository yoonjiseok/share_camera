package com.sharecamera.photo;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.moderation.ModerationService;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.plan.VideoCaps;
import com.sharecamera.room.RoomService;
import com.sharecamera.storage.PhotoStorage;
import com.sharecamera.user.UserService;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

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
            String source,
            Long thumbByteSize,
            Long previewByteSize,
            // Both optional: JPEG when left out.
            String thumbMimeType,
            String previewMimeType) {}

    public record Uploads(String originalUrl, String thumbUrl, String previewUrl) {}

    /** {@code uploads} is null when this uploader's photo with the same hash is already ready. */
    public record UploadStartResponse(PhotoResponse photo, Uploads uploads) {}

    public record PhotoListResponse(List<PhotoResponse> photos, String nextCursor) {}

    public record OriginalUrlResponse(String url, Instant expiresAt) {}

    public record HeartResponse(int heartCount, boolean hearted) {}

    record PhotoRow(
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
            String previewKey,
            String mediaType,
            Integer durationMs) {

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
                    rs.getString("preview_key"),
                    rs.getString("media_type"),
                    rs.getObject("duration_ms", Integer.class));
        }

        boolean video() {
            return mediaType.equals(VIDEO);
        }

        boolean ready() {
            return status.equals("ready");
        }

        boolean lockedFor(UUID viewerId) {
            return locked && !uploaderId.equals(viewerId);
        }
    }

    record GatheringRow(
            UUID id, UUID roomId, String status, boolean limitExempt, boolean event, Instant endedAt) {}

    /** What was declared for one of a photo's three files; size is null in rows from before. */
    record Declared(Long size, String mimeType) {}

    private static final Set<String> ORIGINAL_TYPES =
            Set.of("image/jpeg", "image/heic", "image/heif", "image/png", "image/webp");
    private static final Set<String> COPY_TYPES = Set.of("image/jpeg", "image/webp");
    private static final String DEFAULT_COPY_TYPE = "image/jpeg";
    static final String VIDEO = "video";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String PHOTO_SELECT = """
            SELECT p.id, p.gathering_id, p.room_id, p.uploader_id, p.status, p.source, p.width, p.height,
                   p.taken_at, p.uploaded_at, p.locked, p.lock_expires_at, p.heart_count,
                   p.original_key, p.thumb_key, p.preview_key, p.media_type, p.duration_ms,
                   EXISTS (SELECT 1 FROM hearts h WHERE h.photo_id = p.id AND h.user_id = :viewerId) AS hearted
              FROM photos p
            """;

    static final Pattern CONTENT_HASH = Pattern.compile("^[A-Za-z0-9+/=_-]{16,128}$");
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
    private final ModerationService moderation;
    private final RateLimiter rateLimiter;
    private final AppProperties.Limit limits;
    private final AppProperties.Storage storageConfig;
    private final AppProperties.Gathering gatheringConfig;
    private final AppProperties.Prepaid prepaidConfig;
    private final AppProperties.Video videoConfig;
    private final VideoCaps videoCaps;
    private final Set<UUID> completingVideos = ConcurrentHashMap.newKeySet();

    public PhotoService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            RoomService roomService,
            UserService userService,
            RoomPlans plans,
            PhotoStorage storage,
            PhotoRemover remover,
            ModerationService moderation,
            RateLimiter rateLimiter,
            VideoCaps videoCaps,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.roomService = roomService;
        this.userService = userService;
        this.plans = plans;
        this.storage = storage;
        this.remover = remover;
        this.moderation = moderation;
        this.rateLimiter = rateLimiter;
        this.limits = properties.limit();
        this.storageConfig = properties.storage();
        this.gatheringConfig = properties.gathering();
        this.prepaidConfig = properties.prepaid();
        this.videoConfig = properties.video();
        this.videoCaps = videoCaps;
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
            PhotoRow row = existing.get();
            if (row.video()) {
                // Never a single upload address for a video's file.
                throw new ApiException(ErrorCode.VALIDATION, "사진 정보가 올바르지 않아요.");
            }
            if (!row.ready()) {
                // A resumed upload is accepted under the same rule as a new one.
                requireAccepted(gathering, terms, now);
                tx.executeWithoutResult(status -> {
                    userService.lockActive(userId);
                    roomService.holdRoom(gathering.roomId());
                    roomService.lockMembership(gathering.roomId(), userId);
                    roomService.requireMember(gathering.roomId(), userId);
                    declare(row.id(), request);
                });
            }
            return startResponse(row, userId);
        }

        requireAccepted(gathering, terms, now);
        if (terms.prepaid()) {
            // Refused early here; the decision that counts is made at completion.
            ErrorCode full = reachedCap(gathering.roomId(), userId);
            if (full != null) {
                throw capReached(full);
            }
        }
        tx.executeWithoutResult(status -> insertPending(userId, gathering, request, now));
        PhotoRow row = findLive(gatheringId, userId, request.contentHash())
                .orElseThrow(() -> new IllegalStateException("photo row vanished during upload start"));
        return startResponse(row, userId);
    }

    private void insertPending(UUID userId, GatheringRow gathering, StartUploadRequest request, Instant now) {
        userService.lockActive(userId);
        // A deletion of the room waits for this insert and then removes the row, or has happened
        // and refuses it.
        roomService.holdRoom(gathering.roomId());
        // A kick waits for this insert and then removes the row, or has happened and refuses it.
        roomService.lockMembership(gathering.roomId(), userId);
        roomService.requireMember(gathering.roomId(), userId);
        requirePendingPlace(userId, gathering.roomId());
        UUID photoId = UuidV7.generate();
        // Staging keys: the only ones upload addresses are made for. Completion copies away.
        String prefix = PhotoRemover.STAGING_PREFIX + gathering.roomId() + "/" + gathering.id() + "/" + photoId + "/";
        // Nothing is inserted when the same photo was started twice at once ("찍기" and "고르기").
        jdbc.sql("""
                        INSERT INTO photos (id, gathering_id, room_id, uploader_id, status, source,
                                            original_key, thumb_key, preview_key, content_hash,
                                            byte_size, width, height, mime_type, taken_at, created_at,
                                            thumb_byte_size, thumb_mime_type, preview_byte_size, preview_mime_type)
                        VALUES (:id, :gatheringId, :roomId, :uploaderId, 'pending', :source,
                                :originalKey, :thumbKey, :previewKey, :contentHash,
                                :byteSize, :width, :height, :mimeType, :takenAt, :now,
                                :thumbByteSize, :thumbMimeType, :previewByteSize, :previewMimeType)
                        ON CONFLICT (gathering_id, uploader_id, content_hash) WHERE status <> 'removed' DO NOTHING
                        """)
                .param("id", photoId)
                .param("gatheringId", gathering.id())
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
                .param("thumbByteSize", request.thumbByteSize())
                .param("thumbMimeType", copyType(request.thumbMimeType()))
                .param("previewByteSize", request.previewByteSize())
                .param("previewMimeType", copyType(request.previewMimeType()))
                .update();
    }

    /**
     * Unfinished uploads hold files nobody sees, so there are only so many at once. Those of one
     * uploader all count. Towards the room's limit only those of current members that are recent
     * count, so that uploads nobody is going to finish cannot shut the others out.
     */
    void requirePendingPlace(UUID uploaderId, UUID roomId) {
        record Pending(int mine, int room) {}
        Pending pending = jdbc.sql("""
                        SELECT (SELECT count(*) FROM photos
                                 WHERE uploader_id = :uploaderId AND status = 'pending') AS mine,
                               (SELECT count(*) FROM photos p
                                  JOIN room_members m ON m.room_id = p.room_id AND m.user_id = p.uploader_id
                                 WHERE p.room_id = :roomId AND p.status = 'pending' AND m.left_at IS NULL
                                   AND p.created_at > :countedSince) AS room
                        """)
                .param("uploaderId", uploaderId)
                .param("roomId", roomId)
                .param("countedSince", Db.ts(Db.now().minus(limits.pendingCountedFor())))
                .query((rs, n) -> new Pending(rs.getInt("mine"), rs.getInt("room")))
                .single();
        if (pending.mine() >= limits.maxPendingPerUploader() || pending.room() >= limits.maxPendingPerRoom()) {
            throw new ApiException(ErrorCode.RATE_LIMITED, "끝나지 않은 업로드가 너무 많아요. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** A resumed upload may have made its reduced copies anew: the addresses follow the latest. */
    private void declare(UUID photoId, StartUploadRequest request) {
        jdbc.sql("""
                        UPDATE photos
                           SET byte_size = :byteSize, mime_type = :mimeType,
                               thumb_byte_size = :thumbByteSize, thumb_mime_type = :thumbMimeType,
                               preview_byte_size = :previewByteSize, preview_mime_type = :previewMimeType
                         WHERE id = :id AND status = 'pending'
                        """)
                .param("byteSize", request.byteSize())
                .param("mimeType", request.mimeType())
                .param("thumbByteSize", request.thumbByteSize())
                .param("thumbMimeType", copyType(request.thumbMimeType()))
                .param("previewByteSize", request.previewByteSize())
                .param("previewMimeType", copyType(request.previewMimeType()))
                .param("id", photoId)
                .update();
    }

    /** Original, thumbnail and preview, in that order. */
    List<Declared> declared(UUID photoId) {
        return jdbc.sql("""
                        SELECT byte_size, mime_type, thumb_byte_size, thumb_mime_type,
                               preview_byte_size, preview_mime_type
                          FROM photos WHERE id = :id
                        """)
                .param("id", photoId)
                .query((rs, n) -> List.of(
                        new Declared(rs.getObject("byte_size", Long.class), rs.getString("mime_type")),
                        new Declared(rs.getObject("thumb_byte_size", Long.class), rs.getString("thumb_mime_type")),
                        new Declared(rs.getObject("preview_byte_size", Long.class), rs.getString("preview_mime_type"))))
                .single();
    }

    /**
     * Upload completion (CLAUDE.md "업로드 완료"): checks that the three files are what was
     * declared, copies them out of reach of the upload addresses, then decides visible or locked
     * under the gathering's row lock. Idempotent.
     */
    public PhotoResponse complete(UUID userId, UUID photoId) {
        rateLimiter.uploadComplete(userId);
        PhotoRow photo = findOwnForCompletion(photoId, userId);
        if (photo.ready()) {
            return toResponse(photo, userId);
        }
        if (!photo.video()) {
            return completePending(userId, photo);
        }
        // A video is up to 1 GiB to copy: one completion of it at a time (there is one server).
        // The browser tries again after RATE_LIMITED.
        if (!completingVideos.add(photoId)) {
            throw new ApiException(ErrorCode.RATE_LIMITED, "동영상을 마무리하는 중이에요. 잠시 후 다시 시도해 주세요.");
        }
        try {
            // Read again: the completion that was under way may just have finished.
            PhotoRow current = findOwnForCompletion(photoId, userId);
            return current.ready() ? toResponse(current, userId) : completePending(userId, current);
        } finally {
            completingVideos.remove(photoId);
        }
    }

    private PhotoResponse completePending(UUID userId, PhotoRow photo) {
        RoomPlans.Terms terms = plans.terms(photo.roomId());
        if (photo.video() && !terms.prepaid()) {
            // The payment was refunded meanwhile.
            remover.removeRefused(photo.id(), photo.uploaderId(), PhotoRemover.REASON_PLAN_ENDED, Db.now());
            throw videoNotAllowed();
        }
        requireAccepted(findGathering(photo.gatheringId()), terms, Db.now());
        if (photo.video()) {
            assemble(photo);
        }

        // Network calls to the storage happen before the database transaction starts.
        List<String> staged = List.of(photo.originalKey(), photo.thumbKey(), photo.previewKey());
        requireDeclaredFiles(photo, staged);
        List<String> finals = copyOut(photo, staged);

        // A refusal is thrown after the transaction: the clean-up of the refused photo stays.
        Optional<ErrorCode> refused = tx.execute(status -> finish(photo, staged, finals));
        if (refused != null && refused.isPresent()) {
            throw refusal(refused.get(), photo.roomId());
        }
        return toResponse(findOwnForCompletion(photo.id(), userId), userId);
    }

    /**
     * The uploader's photo, asked for by completion. That it was taken out is told to its
     * uploader as a member only; to anyone else it does not exist.
     */
    PhotoRow findOwnForCompletion(UUID photoId, UUID userId) {
        PhotoRow photo = jdbc.sql(PHOTO_SELECT + " WHERE p.id = :id")
                .param("viewerId", userId)
                .param("id", photoId)
                .query(PhotoRow::fromRow)
                .optional()
                .orElseThrow(PhotoService::photoNotFound);
        roomService.requireNotDeleted(photo.roomId(), userId);
        boolean removed = photo.status().equals("removed");
        if (!photo.uploaderId().equals(userId)) {
            if (removed) {
                throw photoNotFound();
            }
            throw new ApiException(ErrorCode.FORBIDDEN, "내가 올린 사진만 완료할 수 있어요.");
        }
        // Someone who left the room meanwhile no longer adds photos to it, nor gets addresses
        // of one already there.
        roomService.requireMember(photo.roomId(), userId);
        if (removed) {
            throw photoRemoved();
        }
        return photo;
    }

    /**
     * Joins the uploaded parts of a video into its staging file, unless an earlier attempt did.
     * The part numbers and ETags come from the storage, not from the browser.
     */
    private void assemble(PhotoRow video) {
        String key = video.originalKey();
        if (storage.find(key).isPresent()) {
            return;
        }
        Multipart upload = multipart(video.id());
        Optional<List<PhotoStorage.Part>> held = storage.listParts(key, upload.uploadId());
        if (held.isEmpty()) {
            requireAssembled(key);
            return;
        }
        Map<Integer, PhotoStorage.Part> byNumber = new HashMap<>();
        held.get().forEach(part -> byNumber.put(part.number(), part));
        List<PhotoStorage.Part> ordered = new ArrayList<>();
        boolean differs = false;
        for (int number = 1; number <= upload.partCount(); number++) {
            PhotoStorage.Part part = byNumber.get(number);
            if (part == null) {
                throw uploadIncomplete();
            }
            differs |= part.size() != upload.partLength(number);
            ordered.add(part);
        }
        if (differs) {
            remover.removeRefused(video.id(), video.uploaderId(), PhotoRemover.REASON_INVALID_FILE, Db.now());
            throw invalidFile();
        }
        if (!storage.completeMultipart(key, upload.uploadId(), ordered)) {
            requireAssembled(key);
        }
    }

    /** The upload is gone: fine when a concurrent completion joined it, lost otherwise. */
    void requireAssembled(String key) {
        if (storage.find(key).isEmpty()) {
            throw restartRequired();
        }
    }

    /** The multipart upload of a pending video, as it was planned. */
    record Multipart(String uploadId, long byteSize, int partSize) {

        int partCount() {
            return Math.toIntExact((byteSize + partSize - 1) / partSize);
        }

        long partLength(int number) {
            return Math.min(partSize, byteSize - (long) (number - 1) * partSize);
        }
    }

    Multipart multipart(UUID photoId) {
        return jdbc.sql("SELECT upload_id, byte_size, upload_part_size FROM photos WHERE id = :id")
                .param("id", photoId)
                .query((rs, n) -> new Multipart(
                        rs.getString("upload_id"), rs.getLong("byte_size"), rs.getInt("upload_part_size")))
                .single();
    }

    /** A file that differs from what was declared takes the photo out. */
    private void requireDeclaredFiles(PhotoRow photo, List<String> keys) {
        List<Declared> declared = declared(photo.id());
        Set<String> originalTypes = photo.video() ? Set.copyOf(videoConfig.mimeTypes()) : ORIGINAL_TYPES;
        boolean differs = false;
        for (int i = 0; i < keys.size(); i++) {
            PhotoStorage.StoredFile file = storage.find(keys.get(i)).orElseThrow(PhotoService::uploadIncomplete);
            Declared expected = declared.get(i);
            // A row from before the sizes were declared: a resumed start declares them.
            if (expected.size() == null) {
                throw uploadIncomplete();
            }
            Set<String> allowed = i == 0 ? originalTypes : COPY_TYPES;
            differs |= file.size() != expected.size()
                    || !expected.mimeType().equals(file.contentType())
                    || !allowed.contains(expected.mimeType());
        }
        if (differs) {
            remover.removeRefused(photo.id(), photo.uploaderId(), PhotoRemover.REASON_INVALID_FILE, Db.now());
            throw invalidFile();
        }
    }

    /**
     * Copies the files to keys no upload address was ever made for, new ones at every attempt, so
     * that nothing can change a completed photo.
     */
    private List<String> copyOut(PhotoRow photo, List<String> staged) {
        byte[] random = new byte[8];
        RANDOM.nextBytes(random);
        String suffix = "-" + HexFormat.of().formatHex(random);
        String prefix = "photos/" + photo.roomId() + "/" + photo.gatheringId() + "/" + photo.id() + "/";
        List<String> finals =
                List.of(prefix + "original" + suffix, prefix + "thumb" + suffix, prefix + "preview" + suffix);
        remover.queueCopies(finals, Db.now());
        try {
            for (int i = 0; i < staged.size(); i++) {
                storage.copy(staged.get(i), finals.get(i));
            }
        } catch (NoSuchKeyException e) {
            throw uploadIncomplete();
        }
        return finals;
    }

    /** @return why the photo was refused and taken out; empty when it became ready */
    private Optional<ErrorCode> finish(PhotoRow photo, List<String> staged, List<String> finals) {
        // User, room, gathering: the order everywhere.
        userService.lockActive(photo.uploaderId());
        // Room before gathering, as everywhere. The plan cannot change, and the room-wide cap
        // cannot be passed by two photos, while this is held.
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", photo.roomId())
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        // A kick holds the room lock too: either it sees this photo, or this sees the kick.
        roomService.requireMember(photo.roomId(), photo.uploaderId());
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
                .orElseThrow(PhotoService::photoNotFound);
        if (status.equals("removed")) {
            throw photoRemoved();
        }
        if (status.equals("ready")) {
            // A concurrent completion of the same photo won.
            return Optional.empty();
        }

        // Taken under the locks: uploaded_at says which side of a payment or a refund the photo
        // is on, so it must not predate one that this waited for.
        Instant now = Db.now();
        if (photo.video() && !terms.prepaid()) {
            remover.removeRefused(photo.id(), photo.uploaderId(), PhotoRemover.REASON_PLAN_ENDED, now);
            return Optional.of(ErrorCode.VIDEO_NOT_ALLOWED);
        }
        // Checked again under the locks: the gathering or the period may have ended meanwhile.
        requireAccepted(gathering, terms, now);

        if (terms.prepaid()) {
            ErrorCode full = photo.video()
                    ? videoCaps.reached(
                            terms.prepaidTier(),
                            videoCaps.usage(photo.roomId(), photo.uploaderId(), photo.id(), false),
                            multipart(photo.id()).byteSize())
                    : reachedCap(photo.roomId(), photo.uploaderId());
            if (full != null) {
                remover.removeRefused(photo.id(), photo.uploaderId(), PhotoRemover.REASON_OVER_CAP, now);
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
                           SET status = 'ready', uploaded_at = :now, locked = :locked, lock_expires_at = :lockExpiresAt,
                               original_key = :originalKey, thumb_key = :thumbKey, preview_key = :previewKey,
                               upload_id = NULL
                         WHERE id = :id
                        """)
                .param("originalKey", finals.get(0))
                .param("thumbKey", finals.get(1))
                .param("previewKey", finals.get(2))
                .param("now", Db.ts(now))
                .param("locked", locked)
                .param(
                        "lockExpiresAt",
                        locked ? Db.ts(now.plus(limits.lockedRetention())) : null,
                        Types.TIMESTAMP_WITH_TIMEZONE)
                .param("id", photo.id())
                .update();
        remover.keepCopies(finals, staged, now);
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
                          FROM photos WHERE room_id = :roomId AND status = 'ready' AND media_type = 'photo'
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

    /** Why completion took the upload out. */
    private ApiException refusal(ErrorCode code, UUID roomId) {
        return switch (code) {
            case VIDEO_NOT_ALLOWED -> videoNotAllowed();
            case VIDEO_UPLOADER_CAP, VIDEO_ROOM_CAP -> videoCaps.refusal(code, plans.terms(roomId).prepaidTier());
            default -> capReached(code);
        };
    }

    static ApiException videoNotAllowed() {
        return new ApiException(ErrorCode.VIDEO_NOT_ALLOWED, "동영상은 선결제 방에서만 올릴 수 있어요.");
    }

    static ApiException restartRequired() {
        return new ApiException(
                ErrorCode.UPLOAD_RESTART_REQUIRED, "올리던 동영상이 사라졌어요. 처음부터 다시 올려 주세요.");
    }

    private static ApiException invalidFile() {
        return new ApiException(ErrorCode.VALIDATION, "올라온 파일이 사진 정보와 달라요. 다시 올려 주세요.");
    }

    private ApiException capReached(ErrorCode code) {
        return new ApiException(
                code,
                code == ErrorCode.UPLOADER_PHOTO_CAP
                        ? "한 사람이 올릴 수 있는 " + prepaidConfig.maxPhotosPerUploader() + "장을 모두 올렸어요."
                        : "이 방에 담을 수 있는 " + prepaidConfig.maxPhotos() + "장이 모두 찼어요.");
    }

    /** Whether the gathering takes photos now: asked for every upload, new or resumed. */
    void requireAccepted(GatheringRow gathering, RoomPlans.Terms terms, Instant now) {
        // A prepaid room's event gathering goes by the upload period. Its earlier gatherings,
        // the one closed by the purchase included, keep the ordinary window after their end.
        if (terms.prepaid() && gathering.event()) {
            RoomPlans.requireUploadPeriod(terms, now);
            return;
        }
        requireAcceptingUploads(gathering, now);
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
                storage.presignAttachment(photo.originalKey(), storageConfig.originalUrlTtl()), expiresAt);
    }

    /** Address a video is played from: the original as uploaded, fetched in ranges by the player. */
    public OriginalUrlResponse playbackUrl(UUID userId, UUID photoId) {
        PhotoRow video = requireReadyForMember(photoId, userId);
        if (!video.video()) {
            throw new ApiException(ErrorCode.VALIDATION, "동영상만 재생할 수 있어요.");
        }
        Instant expiresAt = Instant.now().plus(videoConfig.playbackUrlTtl());
        return new OriginalUrlResponse(
                storage.presignDownload(video.originalKey(), videoConfig.playbackUrlTtl()), expiresAt);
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

    /**
     * "내 사진 빼기" by the uploader, or the room's creator taking out anyone's photo. Either way
     * the photo disappears for everyone and its files are queued for deletion. For the creator,
     * someone else's photo that is already gone is a success.
     */
    public void remove(UUID userId, UUID photoId) {
        record Row(UUID roomId, UUID uploaderId, boolean removed) {}
        Row photo = jdbc.sql("""
                        SELECT room_id, uploader_id, status = 'removed' AS removed FROM photos WHERE id = :id
                        """)
                .param("id", photoId)
                .query((rs, n) -> new Row(
                        Db.uuid(rs, "room_id"), Db.uuid(rs, "uploader_id"), rs.getBoolean("removed")))
                .optional()
                .orElseThrow(PhotoService::photoNotFound);
        roomService.requireNotDeleted(photo.roomId(), userId);
        if (photo.uploaderId().equals(userId)) {
            // To its uploader a photo that was taken out does not exist any more.
            if (photo.removed()) {
                throw photoNotFound();
            }
            remover.removeByUploader(photoId, userId, Db.now());
        } else if (roomService.isCreator(photo.roomId(), userId) && roomService.isMember(photo.roomId(), userId)) {
            moderation.removePhotos(userId, photo.roomId(), List.of(photoId));
        } else if (photo.removed()) {
            throw photoNotFound();
        } else {
            throw new ApiException(ErrorCode.FORBIDDEN, "내가 올린 사진만 뺄 수 있어요.");
        }
    }

    /** A ready photo in a room the viewer is in, and not locked for the viewer. */
    private PhotoRow requireReadyForMember(UUID photoId, UUID userId) {
        jdbc.sql("SELECT room_id FROM photos WHERE id = :id")
                .param("id", photoId)
                .query((rs, n) -> Db.uuid(rs, "room_id"))
                .optional()
                .ifPresent(roomId -> roomService.requireNotDeleted(roomId, userId));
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

    private void validate(StartUploadRequest request) {
        boolean valid = request != null
                && request.contentHash() != null
                && CONTENT_HASH.matcher(request.contentHash()).matches()
                && fits(request.byteSize(), storageConfig.maxOriginalBytes())
                && fits(request.thumbByteSize(), storageConfig.maxThumbBytes())
                && fits(request.previewByteSize(), storageConfig.maxPreviewBytes())
                && request.width() != null
                && request.width() > 0
                && request.height() != null
                && request.height() > 0
                && request.mimeType() != null
                && ORIGINAL_TYPES.contains(request.mimeType())
                && COPY_TYPES.contains(copyType(request.thumbMimeType()))
                && COPY_TYPES.contains(copyType(request.previewMimeType()))
                && request.takenAt() != null
                && ("camera".equals(request.source()) || "picker".equals(request.source()));
        if (!valid) {
            throw new ApiException(ErrorCode.VALIDATION, "사진 정보가 올바르지 않아요.");
        }
    }

    static boolean validPosters(
            AppProperties.Storage storage,
            Long thumbByteSize,
            String thumbMimeType,
            Long previewByteSize,
            String previewMimeType) {
        return fits(thumbByteSize, storage.maxThumbBytes())
                && fits(previewByteSize, storage.maxPreviewBytes())
                && COPY_TYPES.contains(copyType(thumbMimeType))
                && COPY_TYPES.contains(copyType(previewMimeType));
    }

    static boolean fits(Long size, long max) {
        return size != null && size > 0 && size <= max;
    }

    static String copyType(String declared) {
        return declared == null ? DEFAULT_COPY_TYPE : declared;
    }

    private UploadStartResponse startResponse(PhotoRow row, UUID userId) {
        Uploads uploads = null;
        if (!row.ready()) {
            List<Declared> declared = declared(row.id());
            uploads = new Uploads(
                    presignUpload(row.originalKey(), declared.get(0)),
                    presignUpload(row.thumbKey(), declared.get(1)),
                    presignUpload(row.previewKey(), declared.get(2)));
        }
        return new UploadStartResponse(toResponse(row, userId), uploads);
    }

    String presignUpload(String key, Declared declared) {
        return storage.presignUpload(key, declared.mimeType(), declared.size());
    }

    PhotoResponse toResponse(PhotoRow row, UUID viewerId) {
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
                viewable ? storage.presignDownload(row.previewKey(), storageConfig.viewUrlTtl()) : null,
                row.mediaType(),
                row.durationMs());
    }

    Optional<PhotoRow> findLive(UUID gatheringId, UUID uploaderId, String contentHash) {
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

    GatheringRow findGathering(UUID gatheringId) {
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

    private static ApiException uploadIncomplete() {
        return new ApiException(ErrorCode.UPLOAD_INCOMPLETE, "사진 파일이 아직 다 올라오지 않았어요.");
    }

    private static ApiException photoRemoved() {
        return new ApiException(ErrorCode.PHOTO_REMOVED, "뺀 사진이에요.");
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
