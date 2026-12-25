package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.room.RoomService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Room subscriptions (CLAUDE.md "요금제 규칙"). One person's payment covers the whole room.
 *
 * A room counts as subscribed while its subscription is active or in grace: the free rules
 * (limit, locking, 30-day retention) apply only after the grace period has ended.
 */
@Service
public class SubscriptionService {

    /** Statuses in which the subscription's benefits are in force. */
    public static final String VALID_STATUSES_SQL = "('active', 'grace')";

    public enum ActivationResult {
        /** A new or lapsed subscription became active; the room's locked photos were unlocked. */
        ACTIVATED,
        /** An already active subscription got a new period end. */
        RENEWED,
        ROOM_MISSING,
        NOT_A_MEMBER,
        /** The room already has an active subscription paid by someone else. */
        ROOM_HAS_OTHER_PAYER,
        /** The payer already has an active subscription for another room. */
        PAYER_HAS_OTHER_ROOM
    }

    private record Row(UUID id, UUID roomId, UUID payerId, String status, Instant currentPeriodEnd, Instant graceUntil) {
        static Row fromRow(ResultSet rs, int rowNum) throws SQLException {
            return new Row(
                    Db.uuid(rs, "id"),
                    Db.uuid(rs, "room_id"),
                    Db.uuid(rs, "payer_id"),
                    rs.getString("status"),
                    Db.instant(rs, "current_period_end"),
                    Db.instant(rs, "grace_until"));
        }
    }

    private static final String COLUMNS = "id, room_id, payer_id, status, current_period_end, grace_until";
    private static final UUID NO_ID = new UUID(0, 0);

    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final AppProperties.Subscription config;

    public SubscriptionService(JdbcClient jdbc, RoomService roomService, AppProperties properties) {
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.config = properties.subscription();
    }

    public boolean isRoomSubscribed(UUID roomId) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE room_id = :roomId AND status IN "
                                + VALID_STATUSES_SQL)
                        .param("roomId", roomId)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    @Transactional(readOnly = true)
    public SubscriptionResponse get(UUID userId, UUID roomId) {
        roomService.requireMember(roomId, userId);
        // The row in force if there is one, otherwise the most recent expired one.
        Optional<Row> row = jdbc.sql("SELECT " + COLUMNS + """
                         FROM subscriptions
                         WHERE room_id = :roomId
                         ORDER BY CASE status WHEN 'active' THEN 0 WHEN 'grace' THEN 1 ELSE 2 END,
                                  updated_at DESC, id DESC
                         LIMIT 1
                        """)
                .param("roomId", roomId)
                .query(Row::fromRow)
                .optional();
        boolean subscribedElsewhere = jdbc.sql("""
                        SELECT count(*) FROM subscriptions
                         WHERE payer_id = :userId AND status = 'active' AND room_id <> :roomId
                        """)
                        .param("userId", userId)
                        .param("roomId", roomId)
                        .query(Integer.class)
                        .single()
                > 0;
        return row.map(r -> new SubscriptionResponse(
                        r.status(),
                        r.payerId(),
                        r.payerId().equals(userId),
                        r.currentPeriodEnd(),
                        r.graceUntil(),
                        config.priceKrw(),
                        subscribedElsewhere))
                .orElseGet(() ->
                        new SubscriptionResponse("none", null, false, null, null, config.priceKrw(), subscribedElsewhere));
    }

    /**
     * A purchase or renewal was reported for the store subscription {@code storeRef}.
     *
     * @param requestedRoomId the room the payer chose; may be null on renewals, where the
     *     subscription's existing room is kept
     */
    @Transactional
    public ActivationResult activate(
            UUID requestedRoomId,
            UUID payerId,
            String store,
            String productId,
            String storeRef,
            Instant periodEnd,
            Instant now) {
        Optional<Row> existing = jdbc.sql(
                        "SELECT " + COLUMNS + " FROM subscriptions WHERE store = :store AND store_ref = :storeRef FOR UPDATE")
                .param("store", store)
                .param("storeRef", storeRef)
                .query(Row::fromRow)
                .optional();

        if (existing.isPresent() && existing.get().status().equals("active")) {
            // Renewal of a running subscription. The room stays as it is, even if the payer left it.
            jdbc.sql("""
                            UPDATE subscriptions
                               SET current_period_end = :periodEnd, product_id = :productId, updated_at = :now
                             WHERE id = :id
                            """)
                    .param("periodEnd", Db.ts(periodEnd))
                    .param("productId", productId)
                    .param("now", Db.ts(now))
                    .param("id", existing.get().id())
                    .update();
            return ActivationResult.RENEWED;
        }

        UUID roomId = requestedRoomId != null ? requestedRoomId : existing.map(Row::roomId).orElse(null);
        // The room lock serializes activations of one room, and keeps the free-retention job
        // from removing photos of a room that is being subscribed right now.
        if (roomId == null || !roomService.lockRoom(roomId)) {
            return ActivationResult.ROOM_MISSING;
        }
        boolean sameRoomAsBefore = existing.isPresent() && existing.get().roomId().equals(roomId);
        // Coming back to the same room keeps the original payer, who may have left the room meanwhile.
        UUID payer = sameRoomAsBefore ? existing.get().payerId() : payerId;
        if (!sameRoomAsBefore && !roomService.isMember(roomId, payer)) {
            return ActivationResult.NOT_A_MEMBER;
        }

        UUID existingId = existing.map(Row::id).orElse(NO_ID);
        if (countActive("room_id", roomId, existingId) > 0) {
            return ActivationResult.ROOM_HAS_OTHER_PAYER;
        }
        if (countActive("payer_id", payer, existingId) > 0) {
            return ActivationResult.PAYER_HAS_OTHER_ROOM;
        }

        // A lapsed subscription of this room that is still in grace is replaced by the new one.
        jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', updated_at = :now
                         WHERE room_id = :roomId AND status = 'grace' AND id <> :existingId
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .param("existingId", existingId)
                .update();

        if (existing.isPresent()) {
            jdbc.sql("""
                            UPDATE subscriptions
                               SET room_id = :roomId, payer_id = :payerId, product_id = :productId,
                                   status = 'active', current_period_end = :periodEnd, grace_until = NULL,
                                   updated_at = :now
                             WHERE id = :id
                            """)
                    .param("roomId", roomId)
                    .param("payerId", payer)
                    .param("productId", productId)
                    .param("periodEnd", Db.ts(periodEnd))
                    .param("now", Db.ts(now))
                    .param("id", existingId)
                    .update();
        } else {
            jdbc.sql("""
                            INSERT INTO subscriptions (id, room_id, payer_id, store, product_id, store_ref,
                                                       status, current_period_end, created_at, updated_at)
                            VALUES (:id, :roomId, :payerId, :store, :productId, :storeRef,
                                    'active', :periodEnd, :now, :now)
                            """)
                    .param("id", UuidV7.generate())
                    .param("roomId", roomId)
                    .param("payerId", payer)
                    .param("store", store)
                    .param("productId", productId)
                    .param("storeRef", storeRef)
                    .param("periodEnd", Db.ts(periodEnd))
                    .param("now", Db.ts(now))
                    .update();
        }
        unlockAllPhotos(roomId);
        return ActivationResult.ACTIVATED;
    }

    /**
     * The store reported that the subscription expired: the paid period is over and the
     * grace period (downloads still possible, free rules not yet applied) starts.
     *
     * @return false when there is no such active subscription, or the report is older than
     *     the period already recorded
     */
    @Transactional
    public boolean lapse(String store, String storeRef, Instant periodEnd, Instant now) {
        Optional<Row> existing = jdbc.sql(
                        "SELECT " + COLUMNS + " FROM subscriptions WHERE store = :store AND store_ref = :storeRef FOR UPDATE")
                .param("store", store)
                .param("storeRef", storeRef)
                .query(Row::fromRow)
                .optional();
        if (existing.isEmpty() || !existing.get().status().equals("active")) {
            return false;
        }
        // An expiration of an earlier period that arrives after the renewal must not end the subscription.
        if (periodEnd != null && periodEnd.isBefore(existing.get().currentPeriodEnd())) {
            return false;
        }
        Instant end = periodEnd != null ? periodEnd : now;
        jdbc.sql("""
                        UPDATE subscriptions
                           SET status = 'grace', current_period_end = :end, grace_until = :graceUntil, updated_at = :now
                         WHERE id = :id
                        """)
                .param("end", Db.ts(end))
                .param("graceUntil", Db.ts(end.plus(config.grace())))
                .param("now", Db.ts(now))
                .param("id", existing.get().id())
                .update();
        return true;
    }

    /**
     * Time-based transitions (CLAUDE.md "구독 해지"): active → grace once the paid period is
     * over, grace → expired once the grace period is over. From then on the free rules apply.
     *
     * @return number of rows whose status changed
     */
    @Transactional
    public int runTransitions(Instant now) {
        int toGrace = jdbc.sql("""
                        UPDATE subscriptions
                           SET status = 'grace',
                               grace_until = current_period_end + make_interval(secs => :graceSeconds),
                               updated_at = :now
                         WHERE status = 'active' AND current_period_end <= :cutoff
                        """)
                .param("graceSeconds", config.grace().toSeconds())
                .param("now", Db.ts(now))
                .param("cutoff", Db.ts(now.minus(config.periodEndSlack())))
                .update();
        int toExpired = jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', updated_at = :now
                         WHERE status = 'grace' AND grace_until <= :now
                        """)
                .param("now", Db.ts(now))
                .update();
        return toGrace + toExpired;
    }

    private int countActive(String column, UUID value, UUID exceptId) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE " + column
                        + " = :value AND status = 'active' AND id <> :exceptId")
                .param("value", value)
                .param("exceptId", exceptId)
                .query(Integer.class)
                .single();
    }

    /** CLAUDE.md "구독 시작": every locked photo of the room is unlocked. */
    private void unlockAllPhotos(UUID roomId) {
        // Upload completion decides "locked or not" while holding its gathering's row lock.
        // Taking the same locks here means a completion either sees this subscription, or
        // has committed its lock before the UPDATE below runs and gets unlocked by it.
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
}
