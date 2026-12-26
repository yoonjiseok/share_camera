package com.sharecamera.user;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.photo.PhotoRemover;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Merges a participant without login into the participant who already has the Kakao account
 * being linked (CLAUDE.md "카카오 연결"). Everything moves in the caller's transaction; the
 * emptied participant is marked deleted.
 *
 * Rows that would collide are resolved as follows: one membership per room (earliest join;
 * in the room if either is), one live photo per gathering and file, one heart per photo, one
 * block per pair and no block of oneself. A kick from a room by either one holds for the
 * merged participant, except in a room the account made itself: a creator is never kicked.
 */
@Component
public class AccountMerger {

    private final JdbcClient jdbc;
    private final PhotoRemover photoRemover;

    public AccountMerger(JdbcClient jdbc, PhotoRemover photoRemover) {
        this.jdbc = jdbc;
        this.photoRemover = photoRemover;
    }

    /** @param from has no login identity of its own; the caller holds its user row lock */
    @Transactional(propagation = Propagation.MANDATORY)
    public void merge(UUID from, UUID into, Instant now) {
        lock(from, into);
        // Its withdrawal may have committed while this waited for the lock.
        boolean active = jdbc.sql("SELECT status = 'active' FROM users WHERE id = :id")
                .param("id", into)
                .query(Boolean.class)
                .single();
        if (!active) {
            throw accountGone();
        }
        mergePhotos(from, into, now);
        mergeMemberships(from, into);
        removeUnfinishedWhereKicked(into, now);
        mergeHearts(from, into);
        mergeBlocks(from, into);
        update("UPDATE reports SET reporter_id = :into WHERE reporter_id = :from", from, into);
        update("UPDATE reports SET target_user_id = :into WHERE target_user_id = :from", from, into);
        update("UPDATE photos SET removed_by = :into WHERE removed_by = :from", from, into);
        update("UPDATE rooms SET created_by = :into WHERE created_by = :from", from, into);
        update("UPDATE subscriptions SET payer_id = :into WHERE payer_id = :from", from, into);
        update("UPDATE payments SET payer_id = :into WHERE payer_id = :from", from, into);
        mergeProfile(from, into, now);
    }

    /** The account to merge into was withdrawn meanwhile. */
    public static ApiException accountGone() {
        return new ApiException(ErrorCode.VALIDATION, "연결하려는 계정이 탈퇴됐어요. 다시 시도해 주세요.");
    }

    /** Lock order as everywhere else: users, rooms, gatherings. */
    private void lock(UUID from, UUID into) {
        jdbc.sql("SELECT id FROM users WHERE id IN (:from, :into) ORDER BY id FOR UPDATE")
                .param("from", from)
                .param("into", into)
                .query()
                .listOfRows();
        jdbc.sql("""
                        SELECT id FROM rooms
                         WHERE id IN (SELECT room_id FROM room_members WHERE user_id IN (:from, :into))
                         ORDER BY id FOR UPDATE
                        """)
                .param("from", from)
                .param("into", into)
                .query()
                .listOfRows();
        jdbc.sql("""
                        SELECT id FROM gatherings
                         WHERE room_id IN (SELECT room_id FROM room_members WHERE user_id IN (:from, :into))
                         ORDER BY id FOR UPDATE
                        """)
                .param("from", from)
                .param("into", into)
                .query()
                .listOfRows();
    }

    /**
     * The same file uploaded by both into one gathering may only stay once. The one that stays
     * is a ready one before a pending one, then a visible one before a locked one, then the
     * account's own; the other is removed like any removed photo, and its hearts move over.
     */
    private void mergePhotos(UUID from, UUID into, Instant now) {
        record Pair(UUID kept, UUID dropped, UUID droppedUploader) {}
        List<Pair> duplicates = jdbc.sql("""
                        SELECT a.id AS into_id, b.id AS from_id,
                               (a.status = 'ready')::int * 2 + (NOT a.locked)::int
                                   >= (b.status = 'ready')::int * 2 + (NOT b.locked)::int AS keep_into
                          FROM photos a
                          JOIN photos b ON b.gathering_id = a.gathering_id AND b.content_hash = a.content_hash
                         WHERE a.uploader_id = :into AND b.uploader_id = :from
                           AND a.status <> 'removed' AND b.status <> 'removed'
                         ORDER BY a.gathering_id, a.id
                        """)
                .param("from", from)
                .param("into", into)
                .query((rs, n) -> rs.getBoolean("keep_into")
                        ? new Pair(Db.uuid(rs, "into_id"), Db.uuid(rs, "from_id"), from)
                        : new Pair(Db.uuid(rs, "from_id"), Db.uuid(rs, "into_id"), into))
                .list();
        for (Pair pair : duplicates) {
            jdbc.sql("""
                            INSERT INTO hearts (photo_id, user_id, created_at)
                            SELECT p.id, h.user_id, h.created_at
                              FROM hearts h JOIN photos p ON p.id = :kept AND p.status = 'ready'
                             WHERE h.photo_id = :dropped
                            ON CONFLICT (photo_id, user_id) DO NOTHING
                            """)
                    .param("kept", pair.kept())
                    .param("dropped", pair.dropped())
                    .update();
            recountHearts(pair.kept());
            photoRemover.removeMergedDuplicate(pair.dropped(), pair.droppedUploader(), now);
        }
        update("UPDATE photos SET uploader_id = :into WHERE uploader_id = :from", from, into);
    }

    private void mergeMemberships(UUID from, UUID into) {
        // The account's own rooms never keep it out, whoever it was when it was kicked.
        update("""
                UPDATE room_members b SET kicked_at = NULL
                  FROM rooms r
                 WHERE b.user_id = :from AND r.id = b.room_id AND r.created_by = :into
                """, from, into);
        // Rooms both were in: earliest join; left only when both had left (then the later time),
        // or when either was kicked, which then holds.
        update("""
                UPDATE room_members a
                   SET joined_at = LEAST(a.joined_at, b.joined_at),
                       rejoined_at = GREATEST(a.rejoined_at, b.rejoined_at),
                       kicked_at = GREATEST(a.kicked_at, b.kicked_at),
                       left_at = CASE
                           WHEN a.kicked_at IS NULL AND b.kicked_at IS NULL
                                AND (a.left_at IS NULL OR b.left_at IS NULL) THEN NULL
                           ELSE GREATEST(a.left_at, b.left_at) END
                  FROM room_members b
                 WHERE a.user_id = :into AND b.user_id = :from AND b.room_id = a.room_id
                """, from, into);
        update("""
                DELETE FROM room_members b
                 WHERE b.user_id = :from
                   AND EXISTS (SELECT 1 FROM room_members a WHERE a.user_id = :into AND a.room_id = b.room_id)
                """, from, into);
        update("UPDATE room_members SET user_id = :into WHERE user_id = :from", from, into);
    }

    /** Uploads still under way into a room that keeps the merged participant out are dropped. */
    private void removeUnfinishedWhereKicked(UUID into, Instant now) {
        jdbc.sql("""
                        SELECT p.id FROM photos p
                          JOIN room_members m ON m.room_id = p.room_id AND m.user_id = p.uploader_id
                         WHERE p.uploader_id = :into AND p.status = 'pending' AND m.kicked_at IS NOT NULL
                         ORDER BY p.gathering_id, p.id
                        """)
                .param("into", into)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .forEach(photoId -> photoRemover.removeRefused(photoId, into, PhotoRemover.REASON_KICKED, now));
    }

    private void mergeHearts(UUID from, UUID into) {
        List<UUID> twice = jdbc.sql("""
                        DELETE FROM hearts h
                         WHERE h.user_id = :from
                           AND EXISTS (SELECT 1 FROM hearts o WHERE o.photo_id = h.photo_id AND o.user_id = :into)
                        RETURNING h.photo_id
                        """)
                .param("from", from)
                .param("into", into)
                .query((rs, n) -> Db.uuid(rs, "photo_id"))
                .list();
        update("UPDATE hearts SET user_id = :into WHERE user_id = :from", from, into);
        twice.forEach(this::recountHearts);
    }

    private void recountHearts(UUID photoId) {
        jdbc.sql("UPDATE photos SET heart_count = (SELECT count(*) FROM hearts WHERE photo_id = :id) WHERE id = :id")
                .param("id", photoId)
                .update();
    }

    private void mergeBlocks(UUID from, UUID into) {
        update("""
                INSERT INTO blocks (blocker_id, blocked_id, created_at)
                SELECT :into, blocked_id, created_at FROM blocks
                 WHERE blocker_id = :from AND blocked_id NOT IN (:from, :into)
                ON CONFLICT (blocker_id, blocked_id) DO NOTHING
                """, from, into);
        update("""
                INSERT INTO blocks (blocker_id, blocked_id, created_at)
                SELECT blocker_id, :into, created_at FROM blocks
                 WHERE blocked_id = :from AND blocker_id NOT IN (:from, :into)
                ON CONFLICT (blocker_id, blocked_id) DO NOTHING
                """, from, into);
        jdbc.sql("DELETE FROM blocks WHERE blocker_id = :from OR blocked_id = :from")
                .param("from", from)
                .update();
    }

    /**
     * The account keeps its profile and takes what it lacks from the merged participant, the
     * password included, so that one that was set keeps working. The participant is then
     * marked deleted.
     */
    private void mergeProfile(UUID from, UUID into, Instant now) {
        update("""
                UPDATE users a
                   SET nickname = COALESCE(a.nickname, b.nickname),
                       profile_color = COALESCE(a.profile_color, b.profile_color),
                       age_confirmed_at = COALESCE(a.age_confirmed_at, b.age_confirmed_at),
                       pin_hash = NULL,
                       pin_failed_count = 0,
                       pin_locked_until = NULL
                  FROM users b
                 WHERE a.id = :into AND b.id = :from
                """, from, into);
        jdbc.sql("""
                        UPDATE users
                           SET nickname = NULL, pin_hash = NULL, pin_failed_count = 0, pin_locked_until = NULL,
                               status = 'deleted', deleted_at = :now
                         WHERE id = :from
                        """)
                .param("now", Db.ts(now))
                .param("from", from)
                .update();
    }

    private void update(String sql, UUID from, UUID into) {
        jdbc.sql(sql).param("from", from).param("into", into).update();
    }
}
