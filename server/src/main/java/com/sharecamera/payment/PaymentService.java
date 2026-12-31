package com.sharecamera.payment;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.plan.RoomPlanService;
import com.sharecamera.plan.RoomPlans;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money in and money back.
 *
 * <p><b>The seam for the payment provider</b> (none is chosen): {@link #apply} is the one way a
 * payment changes a room. Whatever integrates a provider calls it only after it has asked the
 * provider itself for the payment's status and amount, never with what a browser reported.
 * When it throws, nothing was recorded or changed, so the caller has to cancel the charge.
 * {@link #refund} is the one way back. Until then only the {@code local} profile's dev
 * controller reaches {@link #apply}; refunds are also made by the operator
 * ({@link #refundByOperator}), which changes our records only.
 *
 * <p>Lock order, as everywhere: user row, room row, gathering rows.
 */
@Service
public class PaymentService {

    public enum Purchase {
        PREPAID,
        SUBSCRIPTION_START,
        SUBSCRIPTION_RENEWAL
    }

    /**
     * A payment the provider confirmed as paid.
     *
     * @param tier and {@code eventDate}: for a prepaid purchase, else null
     * @param periodEnd end of the paid period: for a subscription, else null
     * @param amount KRW the provider says was paid; refused unless it is the configured price
     * @param providerPaymentId the provider's id of this payment; a second call with it changes
     *     nothing
     * @param paidAt when it was paid; the refund window and "used since" count from here
     */
    public record VerifiedPayment(
            Purchase purchase,
            UUID payerId,
            UUID roomId,
            String tier,
            LocalDate eventDate,
            Instant periodEnd,
            int amount,
            String providerPaymentId,
            Instant paidAt) {}

    /**
     * @param changed false when it was refunded already
     * @param planEnded whether the room was taken off what the payment bought
     */
    public record Refunded(Payment payment, boolean changed, boolean planEnded) {}

    private final JdbcClient jdbc;
    private final RoomPlanService planService;
    private final Payments payments;
    private final Prices prices;

    public PaymentService(JdbcClient jdbc, RoomPlanService planService, Payments payments, Prices prices) {
        this.jdbc = jdbc;
        this.planService = planService;
        this.payments = payments;
        this.prices = prices;
    }

    /**
     * Records the payment and gives the room what it bought, both or neither.
     *
     * @return the payment's id
     */
    @Transactional
    public UUID apply(VerifiedPayment payment, Instant now) {
        boolean prepaid = payment.purchase() == Purchase.PREPAID;
        int price = prepaid ? prices.prepaid(payment.tier()) : prices.subscriptionMonthly();
        if (payment.amount() != price) {
            throw new ApiException(ErrorCode.PAYMENT_AMOUNT_MISMATCH, "결제 금액이 요금과 달라요.");
        }
        // Only an active person pays. The lock also holds off their withdrawal.
        if (!lockUser(payment.payerId(), true)) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
        }
        lockRoom(payment.roomId());
        // Asked under the room lock: the same notice may arrive twice at once.
        Optional<UUID> recorded = recorded(payment);
        if (recorded.isPresent()) {
            return recorded.get();
        }

        String kind = prepaid ? RoomPlans.PREPAID : RoomPlans.SUBSCRIPTION;
        // Counted by the unlocking itself, under the room lock: a photo locked a moment ago is in.
        int unlocked = switch (payment.purchase()) {
            case PREPAID -> planService.activatePrepaid(
                    payment.payerId(), payment.roomId(), payment.tier(), payment.eventDate(), now);
            case SUBSCRIPTION_START -> planService.startSubscription(
                    payment.payerId(), payment.roomId(), payment.periodEnd(), now);
            case SUBSCRIPTION_RENEWAL -> {
                renew(payment, now);
                // A subscribed room locks nothing, so there was nothing to open.
                yield 0;
            }
        };
        UUID subscriptionId = prepaid ? null : activeSubscription(payment.roomId());

        UUID id = UuidV7.generate();
        jdbc.sql("""
                        INSERT INTO payments (id, room_id, payer_id, kind, prepaid_tier, subscription_id,
                                              period_end, amount, provider_payment_id, status, paid_at,
                                              unlocked_photo_count)
                        VALUES (:id, :roomId, :payerId, :kind, :tier, :subscriptionId,
                                :periodEnd, :amount, :providerId, 'paid', :paidAt, :unlocked)
                        """)
                .param("id", id)
                .param("roomId", payment.roomId())
                .param("payerId", payment.payerId())
                .param("kind", kind)
                .param("tier", prepaid ? payment.tier() : null, java.sql.Types.VARCHAR)
                .param("subscriptionId", subscriptionId, java.sql.Types.OTHER)
                .param(
                        "periodEnd",
                        prepaid ? null : Db.ts(payment.periodEnd()),
                        java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("amount", payment.amount())
                .param("providerId", payment.providerPaymentId())
                .param("paidAt", Db.ts(payment.paidAt()))
                .param("unlocked", unlocked)
                .update();
        return id;
    }

    /**
     * Refunds the payment in full and ends what it bought: the room is free at once and no
     * photo is changed. Safe to call again: a refunded payment
     * is answered as it is. Refused unless {@link RefundPolicy} allows it, asked under the
     * same locks an upload completion and a renewal take, so only one of the two wins.
     */
    @Transactional
    public Payment refund(UUID paymentId, Instant now) {
        return refundLocked(paymentId, false, now).payment();
    }

    /**
     * A refund by hand. With {@code force} the policy is not asked about a paid payment; all
     * effects are those of {@link #refund}. A forced refund of a payment the room no longer
     * rests on (an earlier period, an earlier purchase) only marks that payment: it must not
     * end what a later payment bought.
     */
    @Transactional
    public Refunded refundByOperator(UUID paymentId, boolean force, Instant now) {
        return refundLocked(paymentId, force, now);
    }

    private Refunded refundLocked(UUID paymentId, boolean force, Instant now) {
        Payments.Owned found = payments.find(paymentId, now).orElseThrow(PaymentService::notFound);
        // Also someone withdrawn meanwhile gets their money back: any status.
        lockUser(found.payerId(), false);
        UUID roomId = found.payment().roomId();
        lockRoom(roomId);
        planService.lockGatherings(roomId);

        // Read again: everything may have changed while this waited.
        Payment payment = payments.find(paymentId, now).orElseThrow(PaymentService::notFound).payment();
        if (payment.status().equals("refunded")) {
            return new Refunded(payment, false, false);
        }
        if (!payment.refundable() && !(force && payment.status().equals("paid"))) {
            throw new RefundRefusedException(payment.refundReason(), refusal(payment.refundReason()));
        }
        // The policy asks this first of a paid payment, so any other answer means it is in force.
        boolean inForce = !RefundPolicy.NOT_IN_FORCE.equals(payment.refundReason());
        // PAYMENT PROVIDER SEAM: no provider is connected, so no money moves here. Once there is
        // one, ask it to cancel the charge (payment's provider_payment_id) at this point, and
        // record the refund only when it confirms; a failure must throw and change nothing.
        jdbc.sql("UPDATE payments SET status = 'refunded', refunded_at = :now WHERE id = :id")
                .param("now", Db.ts(now))
                .param("id", paymentId)
                .update();
        if (inForce) {
            if (payment.kind().equals(RoomPlans.PREPAID)) {
                planService.endPrepaidByRefund(roomId, now);
            } else {
                planService.endSubscriptionByRefund(roomId, now);
            }
        }
        Payment refunded = payments.find(paymentId, now).orElseThrow(PaymentService::notFound).payment();
        return new Refunded(refunded, true, inForce);
    }

    private void renew(VerifiedPayment payment, Instant now) {
        // Only the subscription this person pays, and not one they cancelled.
        boolean renewable = !jdbc.sql("""
                        SELECT id FROM subscriptions
                         WHERE room_id = :roomId AND payer_id = :payerId AND status = 'active'
                           AND cancel_requested_at IS NULL
                        """)
                .param("roomId", payment.roomId())
                .param("payerId", payment.payerId())
                .query()
                .listOfRows()
                .isEmpty();
        if (!renewable || !planService.renewSubscription(payment.roomId(), payment.periodEnd(), now)) {
            throw new ApiException(ErrorCode.PLAN_CHANGE_NOT_ALLOWED, "갱신할 구독이 없어요.");
        }
    }

    private Optional<UUID> recorded(VerifiedPayment payment) {
        record Recorded(UUID id, UUID roomId, UUID payerId, int amount) {}
        Optional<Recorded> row = jdbc.sql(
                        "SELECT id, room_id, payer_id, amount FROM payments WHERE provider_payment_id = :id")
                .param("id", payment.providerPaymentId())
                .query((rs, n) -> new Recorded(
                        Db.uuid(rs, "id"), Db.uuid(rs, "room_id"), Db.uuid(rs, "payer_id"), rs.getInt("amount")))
                .optional();
        if (row.isPresent()
                && !(row.get().roomId().equals(payment.roomId())
                        && row.get().payerId().equals(payment.payerId())
                        && row.get().amount() == payment.amount())) {
            throw new ApiException(ErrorCode.PLAN_CHANGE_NOT_ALLOWED, "이미 다른 결제로 기록된 번호예요.");
        }
        return row.map(Recorded::id);
    }

    private UUID activeSubscription(UUID roomId) {
        return jdbc.sql("SELECT id FROM subscriptions WHERE room_id = :roomId AND status = 'active'")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .single();
    }

    private boolean lockUser(UUID userId, boolean activeOnly) {
        String sql = "SELECT id FROM users WHERE id = :id" + (activeOnly ? " AND status = 'active'" : "")
                + " FOR NO KEY UPDATE";
        return !jdbc.sql(sql).param("id", userId).query().listOfRows().isEmpty();
    }

    // NO KEY: shuts out every other change of the room, but not the foreign key checks of a
    // transaction that holds a gathering this one is waiting for.
    private void lockRoom(UUID roomId) {
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", roomId)
                .query()
                .listOfRows();
    }

    private static String refusal(String reason) {
        return switch (reason) {
            case RefundPolicy.PHOTOS_UNLOCKED -> "잠긴 사진이 풀려서 환불할 수 없어요.";
            case RefundPolicy.PHOTO_UPLOADED -> "사진이 올라온 뒤에는 환불할 수 없어요.";
            case RefundPolicy.GATHERING_STARTED -> "모임을 시작한 뒤에는 환불할 수 없어요.";
            case RefundPolicy.MEMBER_JOINED -> "다른 사람이 방에 들어온 뒤에는 환불할 수 없어요.";
            case RefundPolicy.PERIOD_OVER -> "환불할 수 있는 기간이 지났어요.";
            default -> "환불할 수 없는 결제예요.";
        };
    }

    private static ApiException notFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "결제를 찾을 수 없어요.");
    }
}
