package com.sharecamera.photo;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.photo.PhotoService.GatheringRow;
import com.sharecamera.photo.PhotoService.Multipart;
import com.sharecamera.photo.PhotoService.PhotoRow;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.plan.VideoCaps;
import com.sharecamera.room.RoomService;
import com.sharecamera.storage.PhotoStorage;
import com.sharecamera.user.UserService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Starting and resuming a video upload (CLAUDE.md "동영상"): the file goes straight from the
 * browser to the storage in parts. Completion, the album and removal are the photo's own
 * ({@link PhotoService}, {@link PhotoRemover}).
 */
@Service
public class VideoUploadService {

    public record StartVideoRequest(
            String contentHash,
            Long byteSize,
            String mimeType,
            Long durationMs,
            Integer width,
            Integer height,
            Instant takenAt,
            String source,
            Long thumbByteSize,
            Long previewByteSize,
            // Both optional: JPEG when left out.
            String thumbMimeType,
            String previewMimeType) {}

    /** @param assembled the parts are joined already: nothing left to send but completion */
    public record VideoUpload(int partSize, int partCount, boolean assembled, String thumbUrl, String previewUrl) {}

    /** {@code upload} is null when this uploader's video with the same hash is already ready. */
    public record VideoStartResponse(PhotoResponse photo, VideoUpload upload) {}

    public record PartUrlsRequest(List<Integer> partNumbers) {}

    public record PartUrl(int partNumber, long byteSize, String url) {}

    public record PartUrlsResponse(List<PartUrl> parts, Instant expiresAt) {}

    public record UploadedPart(int partNumber, long byteSize) {}

    public record UploadedPartsResponse(int partSize, int partCount, boolean assembled, List<UploadedPart> parts) {}

    /** The smallest part S3 and R2 take, except as the last one. */
    private static final int MIN_PART_SIZE = 5 * 1024 * 1024;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PhotoService photos;
    private final RoomService roomService;
    private final UserService userService;
    private final RoomPlans plans;
    private final VideoCaps caps;
    private final PhotoStorage storage;
    private final PhotoRemover remover;
    private final RateLimiter rateLimiter;
    private final AppProperties.Video config;
    private final AppProperties.Storage storageConfig;

    public VideoUploadService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PhotoService photos,
            RoomService roomService,
            UserService userService,
            RoomPlans plans,
            VideoCaps caps,
            PhotoStorage storage,
            PhotoRemover remover,
            RateLimiter rateLimiter,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.photos = photos;
        this.roomService = roomService;
        this.userService = userService;
        this.plans = plans;
        this.caps = caps;
        this.storage = storage;
        this.remover = remover;
        this.rateLimiter = rateLimiter;
        this.config = properties.video();
        this.storageConfig = properties.storage();
        if (config.partSize() < MIN_PART_SIZE) {
            throw new IllegalStateException("app.video.part-size must be at least " + MIN_PART_SIZE);
        }
    }

    /**
     * Returns the uploader's video of the same content hash in this gathering, or creates a
     * pending one with a new multipart upload.
     */
    public VideoStartResponse start(UUID userId, UUID gatheringId, StartVideoRequest request) {
        rateLimiter.uploadStart(userId);
        validate(request);
        GatheringRow gathering = photos.findGathering(gatheringId);
        roomService.requireMember(gathering.roomId(), userId);
        userService.requireAgeConfirmed(userId);

        Optional<PhotoRow> existing = photos.findLive(gatheringId, userId, request.contentHash());
        if (existing.isPresent() && !existing.get().video()) {
            throw invalid();
        }
        if (existing.isPresent() && existing.get().ready()) {
            return new VideoStartResponse(photos.toResponse(existing.get(), userId), null);
        }
        RoomPlans.Terms terms = plans.terms(gathering.roomId());
        requirePrepaid(terms);
        Instant now = Db.now();
        photos.requireAccepted(gathering, terms, now);

        if (existing.isPresent()) {
            resume(userId, gathering, existing.get(), request, now);
        } else {
            create(userId, gathering, request, now);
        }
        PhotoRow video = photos.findLive(gatheringId, userId, request.contentHash())
                .orElseThrow(() -> new IllegalStateException("video row vanished during upload start"));
        if (!video.video()) {
            throw invalid();
        }
        return startResponse(video, userId);
    }

    /** Addresses for some parts of the caller's pending video. */
    public PartUrlsResponse partUrls(UUID userId, UUID photoId, PartUrlsRequest request) {
        rateLimiter.uploadParts(userId);
        PhotoRow video = requireOwnPending(userId, photoId);
        RoomPlans.Terms terms = plans.terms(video.roomId());
        requirePrepaid(terms);
        photos.requireAccepted(photos.findGathering(video.gatheringId()), terms, Db.now());

        Multipart upload = photos.multipart(photoId);
        List<Integer> numbers = request == null ? null : request.partNumbers();
        if (numbers == null || numbers.isEmpty() || numbers.size() > config.maxPartAddresses()) {
            throw new ApiException(
                    ErrorCode.VALIDATION, "조각 주소는 한 번에 1~" + config.maxPartAddresses() + "개까지 받을 수 있어요.");
        }
        Set<Integer> seen = new HashSet<>();
        for (Integer number : numbers) {
            if (number == null || number < 1 || number > upload.partCount() || !seen.add(number)) {
                throw new ApiException(ErrorCode.VALIDATION, "조각 번호가 올바르지 않아요.");
            }
        }
        Instant expiresAt = Instant.now().plus(storageConfig.uploadUrlTtl());
        List<PartUrl> urls = new ArrayList<>(numbers.size());
        for (int number : numbers) {
            long length = upload.partLength(number);
            urls.add(new PartUrl(
                    number, length, storage.presignPart(video.originalKey(), upload.uploadId(), number, length)));
        }
        return new PartUrlsResponse(urls, expiresAt);
    }

    /** What the storage already holds of the caller's pending video, to send only the rest. */
    public UploadedPartsResponse uploadedParts(UUID userId, UUID photoId) {
        rateLimiter.uploadParts(userId);
        PhotoRow video = requireOwnPending(userId, photoId);
        Multipart upload = photos.multipart(photoId);
        Optional<List<PhotoStorage.Part>> parts = storage.listParts(video.originalKey(), upload.uploadId());
        if (parts.isEmpty()) {
            photos.requireAssembled(video.originalKey());
            return new UploadedPartsResponse(upload.partSize(), upload.partCount(), true, List.of());
        }
        // Only whole parts: one of another length is sent again.
        List<UploadedPart> whole = parts.get().stream()
                .filter(part -> part.number() <= upload.partCount() && part.size() == upload.partLength(part.number()))
                .map(part -> new UploadedPart(part.number(), part.size()))
                .toList();
        return new UploadedPartsResponse(upload.partSize(), upload.partCount(), false, whole);
    }

    private PhotoRow requireOwnPending(UUID userId, UUID photoId) {
        PhotoRow video = photos.findOwnForCompletion(photoId, userId);
        if (!video.video() || video.ready()) {
            throw new ApiException(ErrorCode.VALIDATION, "올리는 중인 동영상이 아니에요.");
        }
        return video;
    }

    private void create(UUID userId, GatheringRow gathering, StartVideoRequest request, Instant now) {
        // Refused before an upload is made for it; the same is asked again under the lock.
        requireCaps(gathering.roomId(), userId, null, request.byteSize());
        UUID photoId = UuidV7.generate();
        String prefix = PhotoRemover.STAGING_PREFIX + gathering.roomId() + "/" + gathering.id() + "/" + photoId + "/";
        String uploadId = newUpload(prefix + "original", request.mimeType(), now);
        tx.executeWithoutResult(status -> {
            lockForStart(userId, gathering.roomId());
            photos.requirePendingPlace(userId, gathering.roomId());
            // The same video started twice at once: the other one's row is answered.
            if (photos.findLive(gathering.id(), userId, request.contentHash()).isPresent()) {
                return;
            }
            requireCaps(gathering.roomId(), userId, null, request.byteSize());
            int inserted = jdbc.sql("""
                            INSERT INTO photos (id, gathering_id, room_id, uploader_id, status, source,
                                                original_key, thumb_key, preview_key, content_hash,
                                                byte_size, width, height, mime_type, taken_at, created_at,
                                                thumb_byte_size, thumb_mime_type, preview_byte_size, preview_mime_type,
                                                media_type, duration_ms, upload_id, upload_part_size)
                            VALUES (:id, :gatheringId, :roomId, :uploaderId, 'pending', :source,
                                    :originalKey, :thumbKey, :previewKey, :contentHash,
                                    :byteSize, :width, :height, :mimeType, :takenAt, :now,
                                    :thumbByteSize, :thumbMimeType, :previewByteSize, :previewMimeType,
                                    'video', :durationMs, :uploadId, :partSize)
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
                    .param("thumbMimeType", PhotoService.copyType(request.thumbMimeType()))
                    .param("previewByteSize", request.previewByteSize())
                    .param("previewMimeType", PhotoService.copyType(request.previewMimeType()))
                    .param("durationMs", request.durationMs().intValue())
                    .param("uploadId", uploadId)
                    .param("partSize", config.partSize())
                    .update();
            if (inserted == 1) {
                remover.keepUpload(prefix + "original", uploadId);
            }
        });
    }

    /**
     * A known pending video: the posters are declared anew. The file itself must be declared as
     * before; the multipart upload stays unless the storage lost it, then a new one takes its place.
     */
    private void resume(UUID userId, GatheringRow gathering, PhotoRow video, StartVideoRequest request, Instant now) {
        PhotoService.Declared original = photos.declared(video.id()).get(0);
        if (!original.size().equals(request.byteSize()) || !original.mimeType().equals(request.mimeType())) {
            throw invalid();
        }
        Multipart upload = photos.multipart(video.id());
        boolean usable = storage.listParts(video.originalKey(), upload.uploadId()).isPresent()
                || storage.find(video.originalKey()).isPresent();
        String replacement = usable ? null : newUpload(video.originalKey(), request.mimeType(), now);
        tx.executeWithoutResult(status -> {
            lockForStart(userId, gathering.roomId());
            requireCaps(gathering.roomId(), userId, video.id(), request.byteSize());
            int updated = jdbc.sql("""
                            UPDATE photos
                               SET thumb_byte_size = :thumbByteSize, thumb_mime_type = :thumbMimeType,
                                   preview_byte_size = :previewByteSize, preview_mime_type = :previewMimeType
                             WHERE id = :id AND status = 'pending'
                            """)
                    .param("thumbByteSize", request.thumbByteSize())
                    .param("thumbMimeType", PhotoService.copyType(request.thumbMimeType()))
                    .param("previewByteSize", request.previewByteSize())
                    .param("previewMimeType", PhotoService.copyType(request.previewMimeType()))
                    .param("id", video.id())
                    .update();
            if (updated == 0 || replacement == null) {
                return;
            }
            // Only if no concurrent start replaced it first; an unused replacement stays queued.
            int replaced = jdbc.sql("""
                            UPDATE photos SET upload_id = :replacement, upload_part_size = :partSize
                             WHERE id = :id AND upload_id = :previous
                            """)
                    .param("replacement", replacement)
                    .param("partSize", config.partSize())
                    .param("id", video.id())
                    .param("previous", upload.uploadId())
                    .update();
            if (replaced == 1) {
                remover.keepUpload(video.originalKey(), replacement);
            }
        });
    }

    /** A new multipart upload, queued for abortion until a row holds it. */
    private String newUpload(String key, String mimeType, Instant now) {
        String uploadId = storage.startMultipart(key, mimeType);
        remover.queueUpload(key, uploadId, now);
        return uploadId;
    }

    /**
     * User, room, membership: the order everywhere. The room lock keeps two starts from both
     * taking the last place under a cap, and a change of the plan from going unseen.
     */
    private void lockForStart(UUID userId, UUID roomId) {
        userService.lockActive(userId);
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", roomId)
                .query()
                .listOfRows();
        roomService.lockMembership(roomId, userId);
        // Refuses a room deleted while this waited for its lock.
        roomService.requireMember(roomId, userId);
    }

    /** Counts what is under way too, so that nobody starts what cannot finish. */
    private void requireCaps(UUID roomId, UUID userId, UUID except, long byteSize) {
        RoomPlans.Terms terms = plans.terms(roomId);
        requirePrepaid(terms);
        ErrorCode full = caps.reached(terms.prepaidTier(), caps.usage(roomId, userId, except, true), byteSize);
        if (full != null) {
            throw caps.refusal(full, terms.prepaidTier());
        }
    }

    private static void requirePrepaid(RoomPlans.Terms terms) {
        if (!terms.prepaid()) {
            throw PhotoService.videoNotAllowed();
        }
    }

    private VideoStartResponse startResponse(PhotoRow video, UUID userId) {
        if (video.ready()) {
            return new VideoStartResponse(photos.toResponse(video, userId), null);
        }
        Multipart upload = photos.multipart(video.id());
        List<PhotoService.Declared> declared = photos.declared(video.id());
        return new VideoStartResponse(
                photos.toResponse(video, userId),
                new VideoUpload(
                        upload.partSize(),
                        upload.partCount(),
                        storage.find(video.originalKey()).isPresent(),
                        photos.presignUpload(video.thumbKey(), declared.get(1)),
                        photos.presignUpload(video.previewKey(), declared.get(2))));
    }

    private void validate(StartVideoRequest request) {
        boolean wellFormed = request != null
                && request.contentHash() != null
                && PhotoService.CONTENT_HASH.matcher(request.contentHash()).matches()
                && request.byteSize() != null
                && request.byteSize() > 0
                && request.mimeType() != null
                && request.durationMs() != null
                && request.durationMs() > 0
                && request.width() != null
                && request.width() > 0
                && request.height() != null
                && request.height() > 0
                && request.takenAt() != null
                && ("camera".equals(request.source()) || "picker".equals(request.source()))
                && PhotoService.validPosters(
                        storageConfig,
                        request.thumbByteSize(),
                        request.thumbMimeType(),
                        request.previewByteSize(),
                        request.previewMimeType());
        if (!wellFormed) {
            throw invalid();
        }
        if (!config.mimeTypes().contains(request.mimeType())) {
            throw new ApiException(
                    ErrorCode.VIDEO_TYPE_NOT_SUPPORTED, "지원하지 않는 동영상 형식이에요. MP4나 MOV만 올릴 수 있어요.");
        }
        if (request.durationMs() > config.maxDuration().toMillis()) {
            throw new ApiException(
                    ErrorCode.VIDEO_TOO_LONG,
                    "동영상은 " + config.maxDuration().toMinutes() + "분까지 올릴 수 있어요.");
        }
        if (request.byteSize() > config.maxBytes()) {
            throw new ApiException(
                    ErrorCode.VIDEO_TOO_LARGE, "동영상 하나는 " + VideoCaps.size(config.maxBytes()) + "까지 올릴 수 있어요.");
        }
    }

    private static ApiException invalid() {
        return new ApiException(ErrorCode.VALIDATION, "동영상 정보가 올바르지 않아요.");
    }
}
