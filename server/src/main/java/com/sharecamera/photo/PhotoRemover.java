package com.sharecamera.photo;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every way a photo leaves the album goes through this class. Removal is irreversible for
 * the files, so each entry point re-checks its target condition on the locked row right
 * before removing, and files are only queued in storage_deletions here; the storage
 * deletion job is the only code that deletes them.
 *
 * Removing a photo (CLAUDE.md "사진 빼기"): status becomes removed, the three file keys are
 * queued (with the unfinished multipart upload of a pending video), and the oldest locked photo of the same gathering is unlocked when the removal
 * freed a place under the free limit.
 */
@Component
public class PhotoRemover {

    public static final String REASON_UPLOADER_REMOVED = "uploader_removed";
    public static final String REASON_CREATOR_REMOVED = "creator_removed";
    public static final String REASON_OPERATOR_REMOVED = "operator_removed";
    public static final String REASON_KICKED = "kicked";
    public static final String REASON_LEFT_ROOM = "left_room";
    public static final String REASON_WITHDRAWN = "withdrawn";
    public static final String REASON_LOCK_EXPIRED = "lock_expired";
    public static final String REASON_FREE_RETENTION = "free_retention";
    public static final String REASON_PENDING_EXPIRED = "pending_expired";
    public static final String REASON_MERGED_DUPLICATE = "merged_duplicate";
    public static final String REASON_PREPAID_RETENTION = "prepaid_retention";
    public static final String REASON_OVER_CAP = "over_cap";
    public static final String REASON_INVALID_FILE = "invalid_file";
    public static final String REASON_STAGED = "upload_staging";
    public static final String REASON_UNFINISHED_COPY = "unfinished_copy";
    public static final String REASON_UNUSED_UPLOAD = "unused_upload";
    public static final String REASON_PLAN_ENDED = "plan_ended";

    /** Keys under this prefix are the only ones an upload address is ever made for. */
    static final String STAGING_PREFIX = "uploads/";

    private record Target(
            UUID id,
            UUID roomId,
            UUID uploaderId,
            String status,
            boolean locked,
            Instant lockExpiresAt,
            String originalKey,
            String thumbKey,
            String previewKey,
            String uploadId) {}

    /** @param uploadId the multipart upload of a video that was never completed; else null */
    private record Keys(String originalKey, String thumbKey, String previewKey, String uploadId) {}

    private record GatheringRef(UUID id, UUID roomId) {}

    private final JdbcClient jdbc;
    private final int freeLimit;
    private final AppProperties.Limit limits;
    private final Duration grace;
    private final Duration uploadUrlTtl;

    public PhotoRemover(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.limits = properties.limit();
        this.grace = properties.subscription().grace();
        this.uploadUrlTtl = properties.storage().uploadUrlTtl();
        this.freeLimit = limits.freePhotosPerGathering();
    }

    /**
     * The uploader takes their own photo out.
     *
     * @return false when the photo is not (or no longer) a live photo of this uploader
     */
    @Transactional
    public boolean removeByUploader(UUID photoId, UUID uploaderId, Instant now) {
        // removed_by refers to the user: that row is locked before the gathering, as everywhere.
        jdbc.sql("SELECT id FROM users WHERE id = :id FOR KEY SHARE")
                .param("id", uploaderId)
                .query()
                .listOfRows();
        return removeIf(
                photoId,
                REASON_UPLOADER_REMOVED,
                uploaderId,
                now,
                target -> target.uploaderId().equals(uploaderId));
    }

    /**
     * The room's creator takes photos out of their room (CLAUDE.md "방 만든 사람이 사진 빼기").
     * The caller has checked that they may, and holds the user rows and the room row. A photo of
     * another room, or (with {@code onlyUploader}) of someone else, is never touched.
     *
     * @return number of photos that were live and are removed now
     */
    @Transactional
    public int removeByCreator(
            UUID creatorId, UUID roomId, Collection<UUID> photoIds, UUID onlyUploader, Instant now) {
        if (photoIds.isEmpty()) {
            return 0;
        }
        // All gatherings first and in one order, so that two such transactions cannot deadlock.
        jdbc.sql("""
                        SELECT id FROM gatherings
                         WHERE id IN (SELECT gathering_id FROM photos WHERE id IN (:ids) AND room_id = :roomId)
                         ORDER BY id FOR UPDATE
                        """)
                .param("ids", photoIds)
                .param("roomId", roomId)
                .query()
                .listOfRows();
        int removed = 0;
        for (UUID photoId : photoIds) {
            if (removeIf(
                    photoId,
                    REASON_CREATOR_REMOVED,
                    creatorId,
                    now,
                    target -> target.roomId().equals(roomId)
                            && (onlyUploader == null || target.uploaderId().equals(onlyUploader)))) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * The operator takes photos down (reported or illegal content, a deletion request).
     * removed_by stays NULL: no participant did it. With {@code onlyUploader} or
     * {@code onlyRoom}, a photo that is not (or no longer) theirs or there is left alone.
     *
     * @return number of photos that were live and are removed now
     */
    @Transactional
    public int removeByOperator(Collection<UUID> photoIds, UUID onlyUploader, UUID onlyRoom, Instant now) {
        if (photoIds.isEmpty()) {
            return 0;
        }
        jdbc.sql("""
                        SELECT id FROM gatherings
                         WHERE id IN (SELECT gathering_id FROM photos WHERE id IN (:ids))
                         ORDER BY id FOR UPDATE
                        """)
                .param("ids", photoIds)
                .query()
                .listOfRows();
        int removed = 0;
        for (UUID photoId : photoIds) {
            if (removeIf(
                    photoId,
                    REASON_OPERATOR_REMOVED,
                    null,
                    now,
                    target -> (onlyUploader == null || target.uploaderId().equals(onlyUploader))
                            && (onlyRoom == null || target.roomId().equals(onlyRoom)))) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Two participants became one and both had uploaded this file into the gathering: the
     * second copy goes (see AccountMerger).
     */
    @Transactional
    public boolean removeMergedDuplicate(UUID photoId, UUID uploaderId, Instant now) {
        return removeIf(photoId, REASON_MERGED_DUPLICATE, null, now, target -> target.uploaderId().equals(uploaderId));
    }

    /**
     * Someone left a room: their uploads there that were never completed go, as at a kick. Their
     * ready photos stay (CLAUDE.md "방 나가기"). The caller holds the user and room rows.
     */
    @Transactional
    public void removeUnfinishedOfLeaver(UUID uploaderId, UUID roomId, Instant now) {
        List<UUID> photoIds = jdbc.sql("""
                        SELECT id FROM photos
                         WHERE room_id = :roomId AND uploader_id = :uploaderId AND status = 'pending'
                         ORDER BY gathering_id, id
                        """)
                .param("roomId", roomId)
                .param("uploaderId", uploaderId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        for (UUID photoId : photoIds) {
            removeIf(
                    photoId,
                    REASON_LEFT_ROOM,
                    uploaderId,
                    now,
                    target -> target.status().equals("pending")
                            && target.roomId().equals(roomId)
                            && target.uploaderId().equals(uploaderId));
        }
    }

    /** Withdrawal (CLAUDE.md "탈퇴"): every photo the user uploaded, in every room, pending ones included. */
    @Transactional
    public int removeAllOfUploader(UUID uploaderId, Instant now) {
        // Ordered by gathering so two transactions that lock several gatherings cannot deadlock.
        List<UUID> photoIds = jdbc.sql("""
                        SELECT id FROM photos
                         WHERE uploader_id = :uploaderId AND status <> 'removed'
                         ORDER BY gathering_id, id
                        """)
                .param("uploaderId", uploaderId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        int removed = 0;
        for (UUID photoId : photoIds) {
            if (removeIf(photoId, REASON_WITHDRAWN, uploaderId, now, target -> target.uploaderId().equals(uploaderId))) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Upload completion refuses the photo (over a prepaid room's safety cap, or files that are
     * not what was declared): the pending row is taken out and what was uploaded for it is
     * queued for deletion.
     */
    @Transactional
    public boolean removeRefused(UUID photoId, UUID uploaderId, String reason, Instant now) {
        return removeIf(
                photoId,
                reason,
                null,
                now,
                target -> target.status().equals("pending") && target.uploaderId().equals(uploaderId));
    }

    /**
     * Completion is about to copy the uploaded files to these keys. Queued first, so that a copy
     * that no photo ends up using is deleted whatever happens; {@link #keepCopies} takes the
     * winner's out again.
     */
    public void queueCopies(List<String> keys, Instant now) {
        keys.forEach(key -> queue(key, null, REASON_UNFINISHED_COPY, now.plus(uploadUrlTtl), now));
    }

    /** A photo now lives at these keys (and the files it was copied from can go). */
    @Transactional
    public void keepCopies(List<String> keys, List<String> stagedKeys, Instant now) {
        jdbc.sql("DELETE FROM storage_deletions WHERE object_key IN (:keys) AND done_at IS NULL")
                .param("keys", keys)
                .update();
        queueFiles(new Keys(stagedKeys.get(0), stagedKeys.get(1), stagedKeys.get(2), null), REASON_STAGED, now);
    }

    /** Daily job: ids of locked photos whose lock_expires_at has passed. */
    public List<UUID> findExpiredLocked(Instant now) {
        return jdbc.sql("""
                        SELECT p.id FROM photos p
                          JOIN rooms r ON r.id = p.room_id
                         WHERE p.locked AND p.status = 'ready' AND p.lock_expires_at <= :now
                           AND r.deleted_at IS NULL
                         ORDER BY p.lock_expires_at, p.id
                        """)
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }

    /**
     * Removes one photo found by {@link #findExpiredLocked}. The photo may have been
     * unlocked by a payment for the room since it was found, so the condition is checked again on
     * the locked row.
     */
    @Transactional
    public boolean removeExpiredLocked(UUID photoId, Instant now) {
        return removeIf(
                photoId,
                REASON_LOCK_EXPIRED,
                null,
                now,
                target -> target.status().equals("ready")
                        && target.locked()
                        && target.lockExpiresAt() != null
                        && !target.lockExpiresAt().isAfter(now));
    }

    /**
     * "The gathering g (of room r) is due for the free retention": closed longer ago than the
     * free retention, in a free room which, if it was subscribed before, has been free for
     * longer than the grace period, not within the grace of its first refund, and holding no
     * locked photo whose shown removal date is still ahead.
     */
    private static final String PAST_FREE_RETENTION_SQL = """
            g.status = 'closed' AND g.ended_at <= :cutoff
            AND r.plan = 'free'
            AND r.deleted_at IS NULL
            AND (r.coverage_ended_at IS NULL OR r.coverage_ended_at <= :graceCutoff)
            AND (r.refund_grace_until IS NULL OR r.refund_grace_until <= :now)
            AND NOT EXISTS (SELECT 1 FROM photos l
                             WHERE l.gathering_id = g.id AND l.status = 'ready' AND l.locked
                               AND l.lock_expires_at > :now)
            """;

    /**
     * Daily job: closed gatherings that still have photos and are due for the free retention
     * (see {@link #PAST_FREE_RETENTION_SQL}).
     */
    public List<UUID> findGatheringsPastFreeRetention(Instant now) {
        return jdbc.sql("""
                        SELECT g.id FROM gatherings g
                          JOIN rooms r ON r.id = g.room_id
                         WHERE %s
                           AND EXISTS (SELECT 1 FROM photos p WHERE p.gathering_id = g.id AND p.status <> 'removed')
                         ORDER BY g.ended_at, g.id
                        """.formatted(PAST_FREE_RETENTION_SQL))
                .param("cutoff", Db.ts(now.minus(limits.freeRetention())))
                .param("graceCutoff", Db.ts(now.minus(grace)))
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }

    /**
     * Removes all photos of one gathering found by {@link #findGatheringsPastFreeRetention}.
     * Takes the room lock that a change of the room's plan also takes, then checks again
     * that the gathering is still due.
     *
     * @return number of photos removed
     */
    @Transactional
    public int removeGatheringPastFreeRetention(UUID gatheringId, Instant now) {
        Optional<UUID> roomId = jdbc.sql("SELECT room_id FROM gatherings WHERE id = :id")
                .param("id", gatheringId)
                .query((rs, n) -> Db.uuid(rs, "room_id"))
                .optional();
        if (roomId.isEmpty()) {
            return 0;
        }
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                .param("id", roomId.get())
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        boolean stillDue = !jdbc.sql("""
                        SELECT g.id FROM gatherings g
                          JOIN rooms r ON r.id = g.room_id
                         WHERE g.id = :id AND %s
                           FOR UPDATE OF g
                        """.formatted(PAST_FREE_RETENTION_SQL))
                .param("id", gatheringId)
                .param("cutoff", Db.ts(now.minus(limits.freeRetention())))
                .param("graceCutoff", Db.ts(now.minus(grace)))
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .isEmpty();
        if (!stillDue) {
            return 0;
        }
        List<Keys> removed = jdbc.sql("""
                        UPDATE photos
                           SET status = 'removed', removed_at = :now, locked = false, lock_expires_at = NULL
                         WHERE gathering_id = :gatheringId AND status <> 'removed'
                        RETURNING original_key, thumb_key, preview_key, upload_id
                        """)
                .param("now", Db.ts(now))
                .param("gatheringId", gatheringId)
                .query(PhotoRemover::mapKeys)
                .list();
        for (Keys keys : removed) {
            queueFiles(keys, REASON_FREE_RETENTION, now);
        }
        jdbc.sql("UPDATE gatherings SET photo_count = 0 WHERE id = :id")
                .param("id", gatheringId)
                .update();
        return removed.size();
    }

    /** "This prepaid room is past its retention": only a prepaid room, and only from keep_until. */
    private static final String PAST_KEEP_UNTIL_SQL = "plan = 'prepaid' AND keep_until <= :now AND deleted_at IS NULL";

    /** Daily job: prepaid rooms past keep_until that still have photos. */
    public List<UUID> findRoomsPastKeepUntil(Instant now) {
        return jdbc.sql("""
                        SELECT r.id FROM rooms r
                         WHERE %s
                           AND EXISTS (SELECT 1 FROM photos p WHERE p.room_id = r.id AND p.status <> 'removed')
                         ORDER BY r.keep_until, r.id
                        """.formatted(PAST_KEEP_UNTIL_SQL))
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }

    /**
     * Removes all photos of one room found by {@link #findRoomsPastKeepUntil}. The event may
     * have been moved since, so the condition is checked again on the locked room row.
     *
     * @return number of photos removed
     */
    @Transactional
    public int removeRoomPastKeepUntil(UUID roomId, Instant now) {
        boolean stillDue = !jdbc.sql(
                        "SELECT id FROM rooms WHERE id = :id AND %s FOR UPDATE".formatted(PAST_KEEP_UNTIL_SQL))
                .param("id", roomId)
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .isEmpty();
        if (!stillDue) {
            return 0;
        }
        jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId ORDER BY id FOR UPDATE")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        List<Keys> removed = jdbc.sql("""
                        UPDATE photos
                           SET status = 'removed', removed_at = :now, locked = false, lock_expires_at = NULL
                         WHERE room_id = :roomId AND status <> 'removed'
                        RETURNING original_key, thumb_key, preview_key, upload_id
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .query(PhotoRemover::mapKeys)
                .list();
        for (Keys keys : removed) {
            queueFiles(keys, REASON_PREPAID_RETENTION, now);
        }
        jdbc.sql("UPDATE gatherings SET photo_count = 0 WHERE room_id = :roomId")
                .param("roomId", roomId)
                .update();
        return removed.size();
    }

    /**
     * The next photos of a deleted room, pending ones and videos included, taken out as removals
     * by the room's creator. Only ever touches a room that is marked deleted. Set-based, as a
     * room can hold thousands. The caller holds the room and gathering locks.
     *
     * @return number of photos removed; 0 when none is left
     */
    @Transactional
    public int removeOfDeletedRoom(UUID roomId, int limit, Instant now) {
        List<Keys> removed = jdbc.sql("""
                        UPDATE photos p
                           SET status = 'removed', removed_at = :now, removed_by = r.created_by,
                               locked = false, lock_expires_at = NULL
                          FROM rooms r
                         WHERE r.id = :roomId AND r.deleted_at IS NOT NULL AND p.room_id = r.id
                           AND p.status <> 'removed'
                           AND p.id IN (SELECT id FROM photos
                                         WHERE room_id = :roomId AND status <> 'removed'
                                         ORDER BY id
                                         LIMIT :limit)
                        RETURNING p.original_key, p.thumb_key, p.preview_key, p.upload_id
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .param("limit", limit)
                .query(PhotoRemover::mapKeys)
                .list();
        for (Keys keys : removed) {
            queueFiles(keys, REASON_CREATOR_REMOVED, now);
        }
        return removed.size();
    }

    /**
     * Daily job: deletes rows that stayed pending longer than the pending retention. A
     * pending row was never a photo anyone could see; whatever was uploaded for it is queued
     * for deletion.
     *
     * @return number of rows deleted
     */
    @Transactional
    public int deleteStalePending(Instant now) {
        List<Keys> deleted = jdbc.sql("""
                        DELETE FROM photos
                         WHERE status = 'pending' AND created_at <= :cutoff
                        RETURNING original_key, thumb_key, preview_key, upload_id
                        """)
                .param("cutoff", Db.ts(now.minus(limits.pendingRetention())))
                .query(PhotoRemover::mapKeys)
                .list();
        for (Keys keys : deleted) {
            queueFiles(keys, REASON_PENDING_EXPIRED, now);
        }
        return deleted.size();
    }

    private interface Condition {
        boolean holds(Target target);
    }

    private boolean removeIf(UUID photoId, String reason, UUID removedBy, Instant now, Condition condition) {
        Optional<GatheringRef> gathering = jdbc.sql("""
                        SELECT gathering_id, room_id FROM photos WHERE id = :id AND status <> 'removed'
                        """)
                .param("id", photoId)
                .query((rs, n) -> new GatheringRef(Db.uuid(rs, "gathering_id"), Db.uuid(rs, "room_id")))
                .optional();
        if (gathering.isEmpty()) {
            return false;
        }
        UUID gatheringId = gathering.get().id();
        // Same lock as upload completion: counts and locks of one gathering change one at a time.
        jdbc.sql("SELECT id FROM gatherings WHERE id = :id FOR UPDATE")
                .param("id", gatheringId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        Optional<Target> target = jdbc.sql("""
                        SELECT id, room_id, uploader_id, status, locked, lock_expires_at, original_key, thumb_key, preview_key,
                               upload_id
                          FROM photos
                         WHERE id = :id AND status <> 'removed'
                           FOR UPDATE
                        """)
                .param("id", photoId)
                .query((rs, n) -> new Target(
                        Db.uuid(rs, "id"),
                        Db.uuid(rs, "room_id"),
                        Db.uuid(rs, "uploader_id"),
                        rs.getString("status"),
                        rs.getBoolean("locked"),
                        Db.instant(rs, "lock_expires_at"),
                        rs.getString("original_key"),
                        rs.getString("thumb_key"),
                        rs.getString("preview_key"),
                        rs.getString("upload_id")))
                .optional();
        if (target.isEmpty() || !condition.holds(target.get())) {
            return false;
        }

        jdbc.sql("""
                        UPDATE photos
                           SET status = 'removed', removed_at = :now, removed_by = :removedBy,
                               locked = false, lock_expires_at = NULL
                         WHERE id = :id
                        """)
                .param("now", Db.ts(now))
                .param("removedBy", removedBy, java.sql.Types.OTHER)
                .param("id", photoId)
                .update();
        Target gone = target.get();
        queueFiles(new Keys(gone.originalKey(), gone.thumbKey(), gone.previewKey(), gone.uploadId()), reason, now);

        if (target.get().status().equals("ready")) {
            jdbc.sql("UPDATE gatherings SET photo_count = photo_count - 1 WHERE id = :id")
                    .param("id", gatheringId)
                    .update();
            unlockOldestLockedIfRoom(gatheringId);
        }
        return true;
    }

    /**
     * Unlocks the photo that was locked first, but only while fewer photos than the free
     * limit are visible: taking out a photo that was itself locked frees no place.
     */
    private void unlockOldestLockedIfRoom(UUID gatheringId) {
        jdbc.sql("""
                        UPDATE photos SET locked = false, lock_expires_at = NULL
                         WHERE id = (SELECT id FROM photos
                                      WHERE gathering_id = :gatheringId AND status = 'ready' AND locked
                                      ORDER BY uploaded_at, id
                                      LIMIT 1)
                           AND (SELECT count(*) FROM photos
                                 WHERE gathering_id = :gatheringId AND status = 'ready' AND NOT locked) < :limit
                        """)
                .param("gatheringId", gatheringId)
                .param("limit", freeLimit)
                .update();
    }

    /**
     * A multipart upload was just made for this key. Queued to be aborted right away, so that it
     * is never lost; {@link #keepUpload} takes the row out once a photo holds the upload.
     */
    void queueUpload(String key, String uploadId, Instant now) {
        queue(key, uploadId, REASON_UNUSED_UPLOAD, now.plus(uploadUrlTtl), now);
    }

    /** A pending photo now holds this upload: in the same transaction as the row's change. */
    void keepUpload(String key, String uploadId) {
        jdbc.sql("""
                        DELETE FROM storage_deletions
                         WHERE object_key = :key AND upload_id = :uploadId AND done_at IS NULL
                        """)
                .param("key", key)
                .param("uploadId", uploadId)
                .update();
    }

    private static Keys mapKeys(ResultSet rs, int rowNum) throws SQLException {
        return new Keys(
                rs.getString("original_key"),
                rs.getString("thumb_key"),
                rs.getString("preview_key"),
                rs.getString("upload_id"));
    }

    /**
     * A staging file may still be uploaded to while its address lives, so it is not deleted
     * before then: a late upload cannot be left behind.
     */
    private void queueFiles(Keys keys, String reason, Instant now) {
        for (String key : List.of(keys.originalKey(), keys.thumbKey(), keys.previewKey())) {
            String uploadId = key.equals(keys.originalKey()) ? keys.uploadId() : null;
            queue(key, uploadId, reason, key.startsWith(STAGING_PREFIX) ? now.plus(uploadUrlTtl) : now, now);
        }
    }

    private void queue(String key, String uploadId, String reason, Instant dueAt, Instant now) {
        jdbc.sql("""
                        INSERT INTO storage_deletions (id, object_key, upload_id, reason, due_at, created_at)
                        VALUES (:id, :key, :uploadId, :reason, :dueAt, :now)
                        """)
                .param("id", UuidV7.generate())
                .param("key", key)
                .param("uploadId", uploadId, java.sql.Types.VARCHAR)
                .param("reason", reason)
                .param("dueAt", Db.ts(dueAt))
                .param("now", Db.ts(now))
                .update();
    }
}
