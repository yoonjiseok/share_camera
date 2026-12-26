package com.sharecamera.photo;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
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
 * queued, and the oldest locked photo of the same gathering is unlocked when the removal
 * freed a place under the free limit.
 */
@Component
public class PhotoRemover {

    public static final String REASON_UPLOADER_REMOVED = "uploader_removed";
    public static final String REASON_WITHDRAWN = "withdrawn";
    public static final String REASON_LOCK_EXPIRED = "lock_expired";
    public static final String REASON_FREE_RETENTION = "free_retention";
    public static final String REASON_PENDING_EXPIRED = "pending_expired";
    public static final String REASON_MERGED_DUPLICATE = "merged_duplicate";
    public static final String REASON_PREPAID_RETENTION = "prepaid_retention";
    public static final String REASON_OVER_CAP = "over_cap";

    private record Target(
            UUID id,
            UUID uploaderId,
            String status,
            boolean locked,
            Instant lockExpiresAt,
            String originalKey,
            String thumbKey,
            String previewKey) {}

    private record Keys(String originalKey, String thumbKey, String previewKey) {}

    private record GatheringRef(UUID id, UUID roomId) {}

    private final JdbcClient jdbc;
    private final int freeLimit;
    private final AppProperties.Limit limits;
    private final Duration grace;

    public PhotoRemover(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.limits = properties.limit();
        this.grace = properties.subscription().grace();
        this.freeLimit = limits.freePhotosPerGathering();
    }

    /**
     * The uploader takes their own photo out.
     *
     * @return false when the photo is not (or no longer) a live photo of this uploader
     */
    @Transactional
    public boolean removeByUploader(UUID photoId, UUID uploaderId, Instant now) {
        return removeIf(photoId, REASON_UPLOADER_REMOVED, now, target -> target.uploaderId().equals(uploaderId));
    }

    /**
     * Two participants became one and both had uploaded this file into the gathering: the
     * second copy goes (see AccountMerger).
     */
    @Transactional
    public boolean removeMergedDuplicate(UUID photoId, UUID uploaderId, Instant now) {
        return removeIf(photoId, REASON_MERGED_DUPLICATE, now, target -> target.uploaderId().equals(uploaderId));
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
            if (removeIf(photoId, REASON_WITHDRAWN, now, target -> target.uploaderId().equals(uploaderId))) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Upload completion over a prepaid room's safety cap: the photo is refused, so the pending
     * row is taken out and what was uploaded for it is queued for deletion.
     */
    @Transactional
    public boolean removeRefused(UUID photoId, UUID uploaderId, Instant now) {
        return removeIf(
                photoId,
                REASON_OVER_CAP,
                now,
                target -> target.status().equals("pending") && target.uploaderId().equals(uploaderId));
    }

    /** Daily job: ids of locked photos whose lock_expires_at has passed. */
    public List<UUID> findExpiredLocked(Instant now) {
        return jdbc.sql("""
                        SELECT id FROM photos
                         WHERE locked AND status = 'ready' AND lock_expires_at <= :now
                         ORDER BY lock_expires_at, id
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
                now,
                target -> target.status().equals("ready")
                        && target.locked()
                        && target.lockExpiresAt() != null
                        && !target.lockExpiresAt().isAfter(now));
    }

    /**
     * "The gathering g (of room r) is due for the free retention": closed longer ago than the
     * free retention, in a free room which, if it was subscribed before, has been free for
     * longer than the grace period.
     */
    private static final String PAST_FREE_RETENTION_SQL = """
            g.status = 'closed' AND g.ended_at <= :cutoff
            AND r.plan = 'free'
            AND (r.coverage_ended_at IS NULL OR r.coverage_ended_at <= :graceCutoff)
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
                        RETURNING original_key, thumb_key, preview_key
                        """)
                .param("now", Db.ts(now))
                .param("gatheringId", gatheringId)
                .query((rs, n) -> new Keys(
                        rs.getString("original_key"), rs.getString("thumb_key"), rs.getString("preview_key")))
                .list();
        for (Keys keys : removed) {
            queueFiles(keys.originalKey(), keys.thumbKey(), keys.previewKey(), REASON_FREE_RETENTION, now);
        }
        jdbc.sql("UPDATE gatherings SET photo_count = 0 WHERE id = :id")
                .param("id", gatheringId)
                .update();
        return removed.size();
    }

    /** "This prepaid room is past its retention": only a prepaid room, and only from keep_until. */
    private static final String PAST_KEEP_UNTIL_SQL = "plan = 'prepaid' AND keep_until <= :now";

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
                        RETURNING original_key, thumb_key, preview_key
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .query((rs, n) -> new Keys(
                        rs.getString("original_key"), rs.getString("thumb_key"), rs.getString("preview_key")))
                .list();
        for (Keys keys : removed) {
            queueFiles(keys.originalKey(), keys.thumbKey(), keys.previewKey(), REASON_PREPAID_RETENTION, now);
        }
        jdbc.sql("UPDATE gatherings SET photo_count = 0 WHERE room_id = :roomId")
                .param("roomId", roomId)
                .update();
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
                        RETURNING original_key, thumb_key, preview_key
                        """)
                .param("cutoff", Db.ts(now.minus(limits.pendingRetention())))
                .query((rs, n) -> new Keys(
                        rs.getString("original_key"), rs.getString("thumb_key"), rs.getString("preview_key")))
                .list();
        for (Keys keys : deleted) {
            queueFiles(keys.originalKey(), keys.thumbKey(), keys.previewKey(), REASON_PENDING_EXPIRED, now);
        }
        return deleted.size();
    }

    private interface Condition {
        boolean holds(Target target);
    }

    private boolean removeIf(UUID photoId, String reason, Instant now, Condition condition) {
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
                        SELECT id, uploader_id, status, locked, lock_expires_at, original_key, thumb_key, preview_key
                          FROM photos
                         WHERE id = :id AND status <> 'removed'
                           FOR UPDATE
                        """)
                .param("id", photoId)
                .query((rs, n) -> new Target(
                        Db.uuid(rs, "id"),
                        Db.uuid(rs, "uploader_id"),
                        rs.getString("status"),
                        rs.getBoolean("locked"),
                        Db.instant(rs, "lock_expires_at"),
                        rs.getString("original_key"),
                        rs.getString("thumb_key"),
                        rs.getString("preview_key")))
                .optional();
        if (target.isEmpty() || !condition.holds(target.get())) {
            return false;
        }

        jdbc.sql("""
                        UPDATE photos
                           SET status = 'removed', removed_at = :now, locked = false, lock_expires_at = NULL
                         WHERE id = :id
                        """)
                .param("now", Db.ts(now))
                .param("id", photoId)
                .update();
        queueFiles(target.get().originalKey(), target.get().thumbKey(), target.get().previewKey(), reason, now);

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

    private void queueFiles(String originalKey, String thumbKey, String previewKey, String reason, Instant now) {
        OffsetDateTime at = Db.ts(now);
        for (String key : List.of(originalKey, thumbKey, previewKey)) {
            jdbc.sql("""
                            INSERT INTO storage_deletions (id, object_key, reason, due_at, created_at)
                            VALUES (:id, :key, :reason, :now, :now)
                            """)
                    .param("id", UuidV7.generate())
                    .param("key", key)
                    .param("reason", reason)
                    .param("now", at)
                    .update();
        }
    }
}
