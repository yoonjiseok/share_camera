package com.sharecamera.local;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.payment.Payment;
import com.sharecamera.payment.PaymentService;
import com.sharecamera.payment.PaymentService.Purchase;
import com.sharecamera.payment.PaymentService.VerifiedPayment;
import com.sharecamera.payment.Payments;
import com.sharecamera.payment.Prices;
import com.sharecamera.plan.RoomPlanService;
import com.sharecamera.room.RoomDetailResponse;
import com.sharecamera.room.RoomService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local browser preview only: changes a room's plan without a payment, so the paid screens
 * can be tried. Exists solely with the "local" Spring profile; without it this controller is
 * not registered and the paths answer 404. Only the room's creator may call them.
 */
@RestController
@Profile("local")
public class LocalDevController {

    public record DevPrepaidRequest(String tier, LocalDate eventDate) {}

    public record DevEventDateRequest(LocalDate eventDate) {}

    private static final Duration DEV_PERIOD = Duration.ofDays(30);

    private final RoomPlanService planService;
    private final RoomService roomService;
    private final PaymentService paymentService;
    private final Payments payments;
    private final Prices prices;

    public LocalDevController(
            RoomPlanService planService,
            RoomService roomService,
            PaymentService paymentService,
            Payments payments,
            Prices prices) {
        this.planService = planService;
        this.roomService = roomService;
        this.paymentService = paymentService;
        this.payments = payments;
        this.prices = prices;
    }

    @PostMapping("/v1/dev/rooms/{roomId}/prepaid")
    public RoomDetailResponse activatePrepaid(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody DevPrepaidRequest request) {
        pay(Purchase.PREPAID, userId, roomId, request.tier(), request.eventDate(), Db.now());
        return roomService.detail(userId, roomId);
    }

    @PutMapping("/v1/dev/rooms/{roomId}/prepaid/event-date")
    public RoomDetailResponse moveEventDate(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody DevEventDateRequest request) {
        planService.moveEventDateForPreview(userId, roomId, request.eventDate(), Db.now());
        return roomService.detail(userId, roomId);
    }

    @PostMapping("/v1/dev/rooms/{roomId}/subscription")
    public RoomDetailResponse startSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        pay(Purchase.SUBSCRIPTION_START, userId, roomId, null, null, Db.now());
        return roomService.detail(userId, roomId);
    }

    /** Pays one more period of the subscription in force. */
    @PostMapping("/v1/dev/rooms/{roomId}/subscription/renew")
    public RoomDetailResponse renewSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        pay(Purchase.SUBSCRIPTION_RENEWAL, userId, roomId, null, null, Db.now());
        return roomService.detail(userId, roomId);
    }

    /** What a provider's confirmed cancellation will do. Only the payer's own payment. */
    @PostMapping("/v1/dev/payments/{paymentId}/refund")
    public Payment refund(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("paymentId") UUID paymentId) {
        if (payments.find(paymentId, Db.now()).filter(found -> found.payerId().equals(userId)).isEmpty()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "결제를 찾을 수 없어요.");
        }
        return paymentService.refund(paymentId, Db.now());
    }

    /** A made-up confirmed payment of the configured price. */
    private void pay(Purchase purchase, UUID userId, UUID roomId, String tier, LocalDate eventDate, Instant now) {
        boolean prepaid = purchase == Purchase.PREPAID;
        Instant periodEnd = prepaid ? null : now.plus(DEV_PERIOD);
        // A renewal extends the period in force by another one.
        if (purchase == Purchase.SUBSCRIPTION_RENEWAL) {
            RoomDetailResponse.Subscription current =
                    roomService.detail(userId, roomId).subscription();
            if (current != null) {
                periodEnd = current.currentPeriodEnd().plus(DEV_PERIOD);
            }
        }
        paymentService.apply(
                new VerifiedPayment(
                        purchase,
                        userId,
                        roomId,
                        tier,
                        eventDate,
                        periodEnd,
                        prepaid ? prices.prepaid(tier) : prices.subscriptionMonthly(),
                        "dev-" + UUID.randomUUID(),
                        now),
                now);
    }

    @PostMapping("/v1/dev/rooms/{roomId}/subscription/expire")
    public RoomDetailResponse expireSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        planService.expireNowForPreview(userId, roomId, Db.now());
        return roomService.detail(userId, roomId);
    }
}
