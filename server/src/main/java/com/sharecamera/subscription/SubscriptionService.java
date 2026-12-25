package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.room.RoomService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Subscriptions (CLAUDE.md "요금제 규칙"): a subscription belongs to a person and makes every
 * room that person is a member of a subscribed room (see {@link RoomCoverage}).
 *
 * - Start: the locked photos of all the subscriber's rooms are unlocked.
 * - End of the paid period: status expired. Rooms without another subscriber follow the
 *   free rules for new uploads at once and get their coverage end recorded; photos uploaded
 *   while the room was subscribed are never locked afterwards.
 */
@Service
public class SubscriptionService {

    public enum ActivationResult {
        /** A new or expired subscription became active; the subscriber's rooms were unlocked. */
        ACTIVATED,
        /** An already active subscription got a new period end. */
        RENEWED,
        /** No active user with this id (never existed, or withdrew). */
        USER_MISSING
    }

    private record Row(UUID id, UUID userId, String status, Instant currentPeriodEnd) {
        static Row fromRow(ResultSet rs, int rowNum) throws SQLException {
            return new Row(
                    Db.uuid(rs, "id"),
                    Db.uuid(rs, "user_id"),
                    rs.getString("status"),
                    Db.instant(rs, "current_period_end"));
        }
    }

    private static final String COLUMNS = "id, user_id, status, current_period_end";

    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final RoomCoverage coverage;
    private final AppProperties.Subscription config;
    private final AppProperties.Limit limits;

    public SubscriptionService(
            JdbcClient jdbc, RoomService roomService, RoomCoverage coverage, AppProperties properties) {
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.coverage = coverage;
        this.config = properties.subscription();
        this.limits = properties.limit();
    }

    /** The caller's subscription: the active one if there is one, otherwise the most recent expired one. */
    @Transactional(readOnly = true)
    public MySubscriptionResponse mine(UUID userId) {
        Optional<Row> row = jdbc.sql("SELECT " + COLUMNS + """
                         FROM subscriptions
                         WHERE user_id = :userId
                         ORDER BY CASE status WHEN 'active' THEN 0 ELSE 1 END, current_period_end DESC, id DESC
                         LIMIT 1
                        """)
                .param("userId", userId)
                .query(Row::fromRow)
                .optional();
        return new MySubscriptionResponse(
                row.map(Row::status).orElse("none"),
                row.map(Row::currentPeriodEnd).orElse(null),
                config.priceKrw(),
                freeRetentionDays(),
                lockRetentionDays(),
                graceDays());
    }

    /** Whether the room is a subscribed room, for one of its members. */
    @Transactional(readOnly = true)
    public RoomCoverageResponse roomCoverage(UUID userId, UUID roomId) {
        roomService.requireMember(roomId, userId);
        List<UUID> subscriberIds = jdbc.sql("""
                        SELECT m.user_id FROM room_members m
                          JOIN users u ON u.id = m.user_id AND u.status = 'active'
                          JOIN subscriptions s ON s.user_id = m.user_id AND s.status = 'active'
                         WHERE m.room_id = :roomId AND m.left_at IS NULL
                         ORDER BY m.joined_at, m.user_id
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "user_id"))
                .list();
        boolean subscribed = !subscriberIds.isEmpty();
        // A subscribed room has no coverage end, whatever the column still says.
        Instant coverageEndedAt = subscribed
                ? null
                : jdbc.sql("SELECT coverage_ended_at FROM rooms WHERE id = :id")
                        .param("id", roomId)
                        .query((rs, n) -> Optional.ofNullable(Db.instant(rs, "coverage_ended_at")))
                        .single()
                        .orElse(null);
        return new RoomCoverageResponse(
                subscribed,
                subscriberIds.contains(userId),
                subscriberIds,
                coverageEndedAt,
                coverageEndedAt == null ? null : coverageEndedAt.plus(config.grace()),
                config.priceKrw(),
                freeRetentionDays(),
                lockRetentionDays(),
                graceDays());
    }

    /**
     * A purchase or renewal was reported for the store subscription {@code storeRef} of
     * {@code userId}. A person has one subscription in force: if another store subscription
     * of theirs is still active (bought again on another platform), the one reported last
     * takes its place.
     */
    @Transactional
    public ActivationResult activate(
            UUID userId, String store, String productId, String storeRef, Instant periodEnd, Instant now) {
        // The user row lock serializes everything that changes one person's subscription.
        boolean userExists = !jdbc.sql("SELECT id FROM users WHERE id = :id AND status = 'active' FOR UPDATE")
                .param("id", userId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .isEmpty();
        if (!userExists) {
            return ActivationResult.USER_MISSING;
        }
        Optional<Row> existing = jdbc.sql(
                        "SELECT " + COLUMNS + " FROM subscriptions WHERE store = :store AND store_ref = :storeRef FOR UPDATE")
                .param("store", store)
                .param("storeRef", storeRef)
                .query(Row::fromRow)
                .optional();

        if (existing.isPresent()
                && existing.get().status().equals("active")
                && existing.get().userId().equals(userId)) {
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

        boolean wasSubscriber = coverage.hasActiveSubscription(userId);
        // Another store subscription of the same person gives way to the one reported now.
        jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', updated_at = :now
                         WHERE user_id = :userId AND status = 'active'
                        """)
                .param("now", Db.ts(now))
                .param("userId", userId)
                .update();

        // The store subscription moved to another of our accounts (restored purchase): its
        // previous holder loses it.
        Optional<UUID> previousHolder = existing
                .filter(row -> row.status().equals("active") && !row.userId().equals(userId))
                .map(Row::userId);

        if (existing.isPresent()) {
            jdbc.sql("""
                            UPDATE subscriptions
                               SET user_id = :userId, product_id = :productId, status = 'active',
                                   current_period_end = :periodEnd, updated_at = :now
                             WHERE id = :id
                            """)
                    .param("userId", userId)
                    .param("productId", productId)
                    .param("periodEnd", Db.ts(periodEnd))
                    .param("now", Db.ts(now))
                    .param("id", existing.get().id())
                    .update();
        } else {
            jdbc.sql("""
                            INSERT INTO subscriptions (id, user_id, store, product_id, store_ref,
                                                       status, current_period_end, created_at, updated_at)
                            VALUES (:id, :userId, :store, :productId, :storeRef, 'active', :periodEnd, :now, :now)
                            """)
                    .param("id", UuidV7.generate())
                    .param("userId", userId)
                    .param("store", store)
                    .param("productId", productId)
                    .param("storeRef", storeRef)
                    .param("periodEnd", Db.ts(periodEnd))
                    .param("now", Db.ts(now))
                    .update();
        }
        if (!wasSubscriber) {
            // CLAUDE.md "구독 시작": unlock the locked photos of every room the person is in.
            for (UUID roomId : coverage.roomsOf(userId)) {
                coverage.started(roomId);
            }
        }
        previousHolder.ifPresent(holder -> coverageEnded(holder, now));
        return wasSubscriber ? ActivationResult.RENEWED : ActivationResult.ACTIVATED;
    }

    /**
     * The store reported that the subscription expired: the paid period is over.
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
        jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', current_period_end = :end, updated_at = :now
                         WHERE id = :id
                        """)
                .param("end", Db.ts(periodEnd != null ? periodEnd : now))
                .param("now", Db.ts(now))
                .param("id", existing.get().id())
                .update();
        coverageEnded(existing.get().userId(), now);
        return true;
    }

    /**
     * Hourly (CLAUDE.md "구독 종료"): active subscriptions whose paid period is over, past the
     * slack for late renewals, become expired. From then on the free rules apply to the
     * person's rooms that have no other subscriber.
     *
     * @return number of subscriptions that expired
     */
    @Transactional
    public int runTransitions(Instant now) {
        List<UUID> users = jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', updated_at = :now
                         WHERE status = 'active' AND current_period_end <= :cutoff
                        RETURNING user_id
                        """)
                .param("now", Db.ts(now))
                .param("cutoff", Db.ts(now.minus(config.periodEndSlack())))
                .query((rs, n) -> Db.uuid(rs, "user_id"))
                .list();
        for (UUID userId : users) {
            coverageEnded(userId, now);
        }
        return users.size();
    }

    /** The person no longer has an active subscription: their rooms without another subscriber lose coverage. */
    private void coverageEnded(UUID userId, Instant now) {
        for (UUID roomId : coverage.roomsOf(userId)) {
            coverage.endedUnlessStillSubscribed(roomId, now);
        }
    }

    private int freeRetentionDays() {
        return (int) limits.freeRetention().toDays();
    }

    private int lockRetentionDays() {
        return (int) limits.lockedRetention().toDays();
    }

    private int graceDays() {
        return (int) config.grace().toDays();
    }
}
