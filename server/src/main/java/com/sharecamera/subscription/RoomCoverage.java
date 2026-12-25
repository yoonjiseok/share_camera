package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * "구독 방" (CLAUDE.md "요금제 규칙"): a room is a subscribed room while at least one current
 * member (not left, not withdrawn) has an active subscription. Subscriptions belong to
 * people; this class is the one place that turns them into a room's state.
 *
 * A subscribed room has no photo limit and no locking, and keeps its photos. When a room
 * stops being subscribed, rooms.coverage_ended_at records when; for the grace period after
 * it the room's existing photos are still exempt from the free retention.
 *
 * Callers run inside a transaction. Lock order everywhere: room row, then gathering rows.
 */
@Component
public class RoomCoverage {

    /**
     * SQL condition "the room with this id is a subscribed room"; {@code %s} is the room id
     * expression. A subscription counts while its status is active: the hourly job turns it
     * to expired once the paid period (plus the slack for late renewals) is over.
     */
    public static final String SUBSCRIBED_SQL = """
            EXISTS (SELECT 1 FROM room_members cm
                      JOIN users cu ON cu.id = cm.user_id AND cu.status = 'active'
                      JOIN subscriptions cs ON cs.user_id = cm.user_id AND cs.status = 'active'
                     WHERE cm.room_id = %s AND cm.left_at IS NULL)
            """;

    private final JdbcClient jdbc;

    public RoomCoverage(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isSubscribed(UUID roomId) {
        return jdbc.sql("SELECT " + SUBSCRIBED_SQL.formatted(":roomId"))
                .param("roomId", roomId)
                .query(Boolean.class)
                .single();
    }

    public boolean hasActiveSubscription(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :userId AND status = 'active'")
                        .param("userId", userId)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    /** Rooms the user is a current member of, in a fixed order so that locking several cannot deadlock. */
    public List<UUID> roomsOf(UUID userId) {
        return jdbc.sql("""
                        SELECT m.room_id FROM room_members m
                          JOIN rooms r ON r.id = m.room_id AND r.deleted_at IS NULL
                         WHERE m.user_id = :userId AND m.left_at IS NULL
                         ORDER BY m.room_id
                        """)
                .param("userId", userId)
                .query((rs, n) -> Db.uuid(rs, "room_id"))
                .list();
    }

    /**
     * A subscriber now covers the room (their subscription started, or they joined): every
     * locked photo of the room is unlocked and the room's coverage end is cleared.
     * Call after the subscription or membership row was written.
     */
    public void started(UUID roomId) {
        // The room lock also keeps the free-retention job from removing photos of a room
        // that is becoming subscribed right now.
        lockRoom(roomId);
        jdbc.sql("""
                        UPDATE rooms SET coverage_ended_at = NULL, coverage_notice_sent_at = NULL
                         WHERE id = :id AND coverage_ended_at IS NOT NULL
                        """)
                .param("id", roomId)
                .update();
        // Upload completion decides "locked or not" while holding its gathering's row lock.
        // Taking the same locks here means a completion either sees the subscriber, or has
        // committed its lock before the UPDATE below runs and gets unlocked by it.
        jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId ORDER BY id FOR UPDATE")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        jdbc.sql("""
                        UPDATE photos SET locked = false, lock_expires_at = NULL
                         WHERE room_id = :roomId AND locked
                        """)
                .param("roomId", roomId)
                .update();
    }

    /**
     * A subscriber stopped covering the room (their period ended, they left, they withdrew).
     * If no other subscriber is left the room is no longer a subscribed room from {@code now}.
     * Call after the subscription or membership row was changed, and only for rooms that
     * subscriber was a member of.
     *
     * @return true when the room stopped being a subscribed room
     */
    public boolean endedUnlessStillSubscribed(UUID roomId, Instant now) {
        lockRoom(roomId);
        if (isSubscribed(roomId)) {
            return false;
        }
        jdbc.sql("UPDATE rooms SET coverage_ended_at = :now, coverage_notice_sent_at = NULL WHERE id = :id")
                .param("now", Db.ts(now))
                .param("id", roomId)
                .update();
        return true;
    }

    /**
     * Rooms whose grace period after the coverage end is over within {@code notice} and that
     * still have photos, each returned once per coverage end: the room is marked in the same
     * statement.
     */
    public List<UUID> claimGraceEndingNotices(Instant now, Duration grace, Duration notice) {
        return jdbc.sql("""
                        UPDATE rooms r
                           SET coverage_notice_sent_at = :now
                         WHERE r.deleted_at IS NULL
                           AND r.coverage_ended_at IS NOT NULL AND r.coverage_notice_sent_at IS NULL
                           AND r.coverage_ended_at > :endedAfter AND r.coverage_ended_at <= :endedUntil
                           AND EXISTS (SELECT 1 FROM photos p WHERE p.room_id = r.id AND p.status = 'ready')
                        RETURNING r.id
                        """)
                // grace end = coverage_ended_at + grace must lie in (now, now + notice].
                .param("now", Db.ts(now))
                .param("endedAfter", Db.ts(now.minus(grace)))
                .param("endedUntil", Db.ts(now.minus(grace).plus(notice)))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }

    /** Takes the room's row lock for the rest of the transaction. */
    public void lockRoom(UUID roomId) {
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                .param("id", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }
}
