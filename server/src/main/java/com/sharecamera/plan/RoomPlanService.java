package com.sharecamera.plan;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.report.OperatorAlerts;
import com.sharecamera.room.RoomService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every change of a room's plan (CLAUDE.md "선결제", "구독 시작", "구독 갱신", "구독 종료").
 *
 * <p>{@link #activatePrepaid}, {@link #startSubscription} and {@link #renewSubscription} are
 * reached through {@code payment.PaymentService#apply}, which records what was paid, and the
 * two refund endings through {@code PaymentService#refund}. Never expose any of them on an
 * endpoint of their own.
 *
 * <p>Transitions: free to prepaid, free to subscription, subscription to free (the paid
 * period is over, or refunded), prepaid to free (refunded only). A prepaid room cannot change
 * its tier. A subscribed room cannot become prepaid until its subscription ended.
 *
 * <p>Lock order everywhere: user row, room row, gathering rows. Upload completion holds the
 * room row too, so a plan never changes under a photo that is being judged.
 */
@Service
public class RoomPlanService {

    private static final Logger log = LoggerFactory.getLogger(RoomPlanService.class);

    private static final String EVENT_GATHERING_NAME = "행사";

    /** A subscription the caller pays for. */
    public record PaidSubscription(
            UUID roomId, String roomName, Instant currentPeriodEnd, Instant cancelRequestedAt) {}

    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final RoomPlans plans;
    private final AppProperties.Subscription config;
    private final Duration linkExpiry;
    private final Duration refundGrace;
    private final int maxEventDaysAhead;

    private final TransactionTemplate tx;
    private final OperatorAlerts alerts;

    public RoomPlanService(
            JdbcClient jdbc,
            RoomService roomService,
            RoomPlans plans,
            AppProperties properties,
            TransactionTemplate tx,
            OperatorAlerts alerts) {
        this.tx = tx;
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.plans = plans;
        this.config = properties.subscription();
        this.linkExpiry = properties.invite().expiry();
        this.refundGrace = properties.refund().grace();
        this.maxEventDaysAhead = properties.prepaid().maxEventDaysAhead();
    }

    /**
     * The room becomes a prepaid room for one event: an open gathering is closed, the event
     * gathering is opened, every locked photo is unlocked and the room's links stay usable
     * until the upload period ends. The closed gathering still takes uploads for the ordinary
     * window after its end.
     *
     * @param payerId the room's creator
     * @return number of locked photos that were unlocked
     */
    @Transactional
    public int activatePrepaid(UUID payerId, UUID roomId, String tier, LocalDate eventDate, Instant now) {
        lockAsCreator(payerId, roomId);
        RoomPlans.Terms terms = plans.terms(roomId);
        if (terms.prepaid()) {
            throw notAllowed("이미 선결제한 방이에요.");
        }
        if (!terms.free()) {
            throw notAllowed("구독 중인 방은 선결제 방으로 바꿀 수 없어요. 구독이 끝난 뒤에 바꿔 주세요.");
        }
        if (tier == null) {
            throw new ApiException(ErrorCode.VALIDATION, "인원 단계를 골라 주세요.");
        }
        plans.tierCap(tier);
        requireNotPast(eventDate, now);

        lockGatherings(roomId);
        jdbc.sql("""
                        UPDATE gatherings SET status = 'closed', ended_at = :now
                         WHERE room_id = :roomId AND status = 'open'
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .update();
        RoomPlans.Window window = plans.window(eventDate);
        jdbc.sql("""
                        UPDATE rooms
                           SET plan = 'prepaid', prepaid_tier = :tier, event_date = :eventDate,
                               upload_from = :from, upload_until = :until, keep_until = :keep,
                               coverage_ended_at = NULL
                         WHERE id = :id
                        """)
                .param("tier", tier)
                .param("eventDate", eventDate)
                .param("from", Db.ts(window.uploadFrom()))
                .param("until", Db.ts(window.uploadUntil()))
                .param("keep", Db.ts(window.keepUntil()))
                .param("id", roomId)
                .update();
        jdbc.sql("""
                        INSERT INTO gatherings (id, room_id, name, status, limit_exempt, is_event, started_at, photo_count)
                        VALUES (:id, :roomId, :name, 'open', false, true, :now, 0)
                        """)
                .param("id", UuidV7.generate())
                .param("roomId", roomId)
                .param("name", EVENT_GATHERING_NAME)
                .param("now", Db.ts(now))
                .update();
        int unlocked = unlockAll(roomId);
        moveInvites(roomId, window.keepUntil(), now);
        return unlocked;
    }

    /**
     * The creator moves the event, as long as no photo of it was completed. The upload period,
     * the retention and the room's links move with it; an event that had already closed without
     * a photo opens again.
     */
    @Transactional
    public void changeEventDate(UUID userId, UUID roomId, LocalDate eventDate, Instant now) {
        // Completing an upload holds the room lock too, so one of the two sees the other.
        lockAsCreator(userId, roomId);
        requirePrepaid(roomId);
        if (plans.eventHasPhotos(roomId)) {
            throw new ApiException(ErrorCode.EVENT_DATE_LOCKED, "사진이 올라온 뒤에는 행사 날짜를 바꿀 수 없어요");
        }
        requireNotPast(eventDate, now);
        reopenEvent(roomId, applyEventDate(roomId, eventDate, now), now);
    }

    /**
     * Local preview and tests only: puts the event on any date, past ones included, so that
     * every stage of a prepaid room can be looked at. The event gathering is reopened when
     * the upload period is not over any more.
     */
    @Transactional
    public void moveEventDateForPreview(UUID userId, UUID roomId, LocalDate eventDate, Instant now) {
        lockAsCreator(userId, roomId);
        requirePrepaid(roomId);
        requireSaneDate(eventDate, now);
        reopenEvent(roomId, applyEventDate(roomId, eventDate, now), now);
    }

    /**
     * The first period of a room's subscription was paid: every locked photo is unlocked and
     * the room has no photo limit while it is subscribed.
     *
     * @param payerId the room's creator
     * @return number of locked photos that were unlocked
     */
    @Transactional
    public int startSubscription(UUID payerId, UUID roomId, Instant periodEnd, Instant now) {
        lockAsCreator(payerId, roomId);
        RoomPlans.Terms terms = plans.terms(roomId);
        if (terms.prepaid()) {
            throw notAllowed("선결제한 방은 구독 방으로 바꿀 수 없어요.");
        }
        if (!terms.free()) {
            throw new ApiException(ErrorCode.ALREADY_SUBSCRIBED, "이미 구독 중인 방이에요.");
        }
        lockGatherings(roomId);
        jdbc.sql("""
                        INSERT INTO subscriptions (id, room_id, payer_id, status, current_period_end,
                                                   created_at, updated_at)
                        VALUES (:id, :roomId, :payerId, 'active', :periodEnd, :now, :now)
                        """)
                .param("id", UuidV7.generate())
                .param("roomId", roomId)
                .param("payerId", payerId)
                .param("periodEnd", Db.ts(periodEnd))
                .param("now", Db.ts(now))
                .update();
        jdbc.sql("UPDATE rooms SET plan = 'subscription', coverage_ended_at = NULL WHERE id = :id")
                .param("id", roomId)
                .update();
        return unlockAll(roomId);
    }

    /**
     * A further period was paid. The period end only moves forward.
     *
     * @return false when the room has no subscription in force (it must be started again)
     */
    @Transactional
    public boolean renewSubscription(UUID roomId, Instant periodEnd, Instant now) {
        return jdbc.sql("""
                        UPDATE subscriptions
                           SET current_period_end = GREATEST(current_period_end, :periodEnd), updated_at = :now
                         WHERE room_id = :roomId AND status = 'active'
                        """)
                        .param("periodEnd", Db.ts(periodEnd))
                        .param("now", Db.ts(now))
                        .param("roomId", roomId)
                        .update()
                == 1;
    }

    /**
     * "해지": only the payer, who need not be a member any more. The subscription stays in
     * force until its period ends. Asking again changes nothing.
     */
    @Transactional
    public PaidSubscription requestCancel(UUID userId, UUID roomId, Instant now) {
        roomService.lockRoom(roomId);
        UUID payerId = jdbc.sql("SELECT payer_id FROM subscriptions WHERE room_id = :roomId AND status = 'active'")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "payer_id"))
                .optional()
                .orElse(null);
        if (!userId.equals(payerId)) {
            // Someone outside the room learns nothing about it.
            if (payerId == null || !roomService.isMember(roomId, userId)) {
                roomService.requireMember(roomId, userId);
                throw new ApiException(ErrorCode.NOT_FOUND, "구독 중인 방이 아니에요.");
            }
            throw new ApiException(ErrorCode.FORBIDDEN, "결제한 사람만 해지할 수 있어요.");
        }
        jdbc.sql("""
                        UPDATE subscriptions SET cancel_requested_at = :now, updated_at = :now
                         WHERE room_id = :roomId AND status = 'active' AND cancel_requested_at IS NULL
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .update();
        return paidBy(userId).stream()
                .filter(subscription -> subscription.roomId().equals(roomId))
                .findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "구독 중인 방이 아니에요."));
    }

    /** The subscriptions in force that the person pays for. */
    public List<PaidSubscription> paidBy(UUID userId) {
        return jdbc.sql("""
                        SELECT s.room_id, r.name, s.current_period_end, s.cancel_requested_at
                          FROM subscriptions s JOIN rooms r ON r.id = s.room_id
                         WHERE s.payer_id = :userId AND s.status = 'active'
                         ORDER BY s.created_at, s.id
                        """)
                .param("userId", userId)
                .query((rs, n) -> new PaidSubscription(
                        Db.uuid(rs, "room_id"),
                        rs.getString("name"),
                        Db.instant(rs, "current_period_end"),
                        Db.instant(rs, "cancel_requested_at")))
                .list();
    }

    /**
     * Hourly: subscriptions whose paid period is over, past the slack for late renewals,
     * expire. The room is free from now: new photos are limited, photos uploaded before stay
     * as they are, and the grace period starts.
     *
     * Each room in its own transaction: one that fails is rolled back alone and tried again
     * next run.
     *
     * @return number of subscriptions that expired
     */
    public int expireEndedSubscriptions(Instant now) {
        Instant cutoff = now.minus(config.periodEndSlack());
        List<UUID> roomIds = jdbc.sql("""
                        SELECT room_id FROM subscriptions
                         WHERE status = 'active' AND current_period_end <= :cutoff
                         ORDER BY room_id
                        """)
                .param("cutoff", Db.ts(cutoff))
                .query((rs, n) -> Db.uuid(rs, "room_id"))
                .list();
        int expired = 0;
        int failed = 0;
        for (UUID roomId : roomIds) {
            try {
                Boolean done = tx.execute(status -> {
                    roomService.lockRoom(roomId);
                    // Checked again under the lock: a renewal may just have arrived.
                    return expire(roomId, cutoff, now, true);
                });
                if (Boolean.TRUE.equals(done)) {
                    expired++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("Expiring the subscription of room {} failed", roomId, e);
            }
        }
        if (failed > 0) {
            alerts.raise("job-items:subscription expiry", "구독 만료 처리에서 " + failed + "건이 실패했어요. 서버 로그를 확인해 주세요.");
        }
        return expired;
    }

    /** Local preview and tests only: ends the room's subscription without waiting for the period. */
    @Transactional
    public void expireNowForPreview(UUID userId, UUID roomId, Instant now) {
        lockAsCreator(userId, roomId);
        if (!expire(roomId, null, now, true)) {
            throw new ApiException(ErrorCode.NOT_FOUND, "구독 중인 방이 아니에요.");
        }
    }

    /**
     * @param cutoff only a period that ended by then; null for any
     * @param startGrace whether the room's coverage ends now, which starts the grace
     */
    private boolean expire(UUID roomId, Instant cutoff, Instant now, boolean startGrace) {
        int changed = jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', updated_at = :now
                         WHERE room_id = :roomId AND status = 'active'
                           AND (CAST(:cutoff AS timestamptz) IS NULL OR current_period_end <= :cutoff)
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .param("cutoff", cutoff == null ? null : Db.ts(cutoff), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        if (changed == 0) {
            return false;
        }
        jdbc.sql("""
                        UPDATE rooms
                           SET plan = 'free',
                               coverage_ended_at = CASE WHEN :startGrace THEN :now ELSE coverage_ended_at END
                         WHERE id = :id
                        """)
                .param("startGrace", startGrace)
                .param("now", Db.ts(now))
                .param("id", roomId)
                .update();
        return true;
    }

    /**
     * The prepaid payment was refunded, unused: the event gathering is closed and becomes an
     * ordinary one (a later purchase opens its own), the room is free with its usual link
     * expiry. No photo is changed: the free limit applies to new uploads only. The room's
     * first refund starts a short grace. The caller holds the room and gathering locks.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void endPrepaidByRefund(UUID roomId, Instant now) {
        jdbc.sql("""
                        UPDATE gatherings
                           SET status = 'closed', is_event = false,
                               ended_at = CASE WHEN status = 'open' THEN :now ELSE ended_at END
                         WHERE room_id = :roomId AND is_event
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .update();
        // No coverage end: a refunded plan was not used, so no subscription grace starts.
        jdbc.sql("""
                        UPDATE rooms
                           SET plan = 'free', prepaid_tier = NULL, event_date = NULL, upload_from = NULL,
                               upload_until = NULL, keep_until = NULL
                         WHERE id = :id AND plan = 'prepaid'
                        """)
                .param("id", roomId)
                .update();
        // A free room's link lasts from when it was made. Dead links stay dead.
        jdbc.sql("""
                        UPDATE invites SET expires_at = created_at + make_interval(secs => :seconds)
                         WHERE room_id = :roomId AND revoked_at IS NULL AND expires_at > :now
                        """)
                .param("seconds", (double) linkExpiry.toSeconds())
                .param("roomId", roomId)
                .param("now", Db.ts(now))
                .update();
        startRefundGrace(roomId, now);
    }

    /**
     * A subscription payment was refunded: the subscription ends at once, not at its period
     * end. The subscription grace starts only when an earlier period of this subscription stays
     * paid for (a renewal is taken back); refunding its first payment does not start it. The
     * room's first refund of any kind starts the short refund grace. No photo is changed.
     * The caller has marked the payment refunded and holds the room and gathering locks.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void endSubscriptionByRefund(UUID roomId, Instant now) {
        boolean paidBefore = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM payments p
                                         JOIN subscriptions s ON s.id = p.subscription_id
                                        WHERE s.room_id = :roomId AND s.status = 'active' AND p.status = 'paid')
                        """)
                .param("roomId", roomId)
                .query(Boolean.class)
                .single();
        expire(roomId, null, now, paidBefore);
        startRefundGrace(roomId, now);
    }

    /**
     * Once per room: a value already there, long past or not, stays, so that paying and
     * refunding again cannot put off the deletion of a free room's photos.
     */
    private void startRefundGrace(UUID roomId, Instant now) {
        jdbc.sql("UPDATE rooms SET refund_grace_until = :until WHERE id = :id AND refund_grace_until IS NULL")
                .param("until", Db.ts(now.plus(refundGrace)))
                .param("id", roomId)
                .update();
    }

    /** Locks the payer and the room; refuses anyone but the room's creator. */
    private void lockAsCreator(UUID userId, UUID roomId) {
        // The user row lock keeps a withdrawal from passing while its payment is being applied.
        boolean active = !jdbc.sql("SELECT id FROM users WHERE id = :id AND status = 'active' FOR NO KEY UPDATE")
                .param("id", userId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .isEmpty();
        if (!active) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
        }
        roomService.lockRoom(roomId);
        roomService.requireMember(roomId, userId);
        if (!roomService.isCreator(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "방을 만든 사람만 할 수 있어요.");
        }
    }

    private RoomPlans.Terms requirePrepaid(UUID roomId) {
        RoomPlans.Terms terms = plans.terms(roomId);
        if (!terms.prepaid()) {
            throw notAllowed("선결제 방이 아니에요.");
        }
        return terms;
    }

    private void requireNotPast(LocalDate eventDate, Instant now) {
        requireSaneDate(eventDate, now);
        if (eventDate.isBefore(RoomPlans.today(now))) {
            throw new ApiException(ErrorCode.VALIDATION, "행사 날짜는 오늘이나 그 뒤로 정해 주세요.");
        }
    }

    /** A date that is there and not too far ahead; past ones are the caller's business. */
    private void requireSaneDate(LocalDate eventDate, Instant now) {
        if (eventDate == null || eventDate.getYear() < 1) {
            throw new ApiException(ErrorCode.VALIDATION, "행사 날짜를 정해 주세요.");
        }
        if (eventDate.isAfter(RoomPlans.today(now).plusDays(maxEventDaysAhead))) {
            String span = maxEventDaysAhead % 365 == 0
                    ? maxEventDaysAhead / 365 + "년"
                    : maxEventDaysAhead + "일";
            throw new ApiException(ErrorCode.VALIDATION, "행사 날짜는 " + span + " 안으로 정해 주세요.");
        }
    }

    private RoomPlans.Window applyEventDate(UUID roomId, LocalDate eventDate, Instant now) {
        RoomPlans.Window window = plans.window(eventDate);
        jdbc.sql("""
                        UPDATE rooms
                           SET event_date = :eventDate, upload_from = :from, upload_until = :until, keep_until = :keep
                         WHERE id = :id
                        """)
                .param("eventDate", eventDate)
                .param("from", Db.ts(window.uploadFrom()))
                .param("until", Db.ts(window.uploadUntil()))
                .param("keep", Db.ts(window.keepUntil()))
                .param("id", roomId)
                .update();
        moveInvites(roomId, window.keepUntil(), now);
        return window;
    }

    /** The event gathering is open while the upload period is not over. */
    private void reopenEvent(UUID roomId, RoomPlans.Window window, Instant now) {
        if (window.uploadUntil().isAfter(now)) {
            jdbc.sql("UPDATE gatherings SET status = 'open', ended_at = NULL WHERE room_id = :roomId AND is_event")
                    .param("roomId", roomId)
                    .update();
        }
    }

    /**
     * A prepaid room's link is valid until its photos are deleted: after the upload period people
     * still come in to look and download. Replaced links stay dead.
     */
    private void moveInvites(UUID roomId, Instant expiresAt, Instant now) {
        jdbc.sql("""
                        UPDATE invites SET expires_at = :expiresAt
                         WHERE room_id = :roomId AND revoked_at IS NULL AND expires_at > :now
                        """)
                .param("expiresAt", Db.ts(expiresAt))
                .param("roomId", roomId)
                .param("now", Db.ts(now))
                .update();
    }

    /** After the room lock, as everywhere. */
    public void lockGatherings(UUID roomId) {
        jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId ORDER BY id FOR UPDATE")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
    }

    private int unlockAll(UUID roomId) {
        return jdbc.sql("UPDATE photos SET locked = false, lock_expires_at = NULL WHERE room_id = :roomId AND locked")
                .param("roomId", roomId)
                .update();
    }

    private static ApiException notAllowed(String message) {
        return new ApiException(ErrorCode.PLAN_CHANGE_NOT_ALLOWED, message);
    }
}
