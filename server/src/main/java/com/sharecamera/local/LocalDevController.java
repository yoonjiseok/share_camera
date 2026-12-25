package com.sharecamera.local;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.room.RoomService;
import com.sharecamera.subscription.SubscriptionResponse;
import com.sharecamera.subscription.SubscriptionService;
import com.sharecamera.subscription.SubscriptionService.ActivationResult;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local browser preview only: switches a room's subscription on and off without a store
 * purchase, so the paywall flow can be tried. Exists solely with the "local" Spring profile;
 * without it this controller is not registered and the path answers 404.
 */
@RestController
@Profile("local")
public class LocalDevController {

    public record DevSubscriptionRequest(Boolean active) {}

    private static final Duration DEV_PERIOD = Duration.ofDays(30);

    private final SubscriptionService subscriptionService;
    private final RoomService roomService;
    private final JdbcClient jdbc;

    public LocalDevController(SubscriptionService subscriptionService, RoomService roomService, JdbcClient jdbc) {
        this.subscriptionService = subscriptionService;
        this.roomService = roomService;
        this.jdbc = jdbc;
    }

    @PostMapping("/v1/dev/rooms/{roomId}/subscription")
    @Transactional
    public SubscriptionResponse setSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody DevSubscriptionRequest request) {
        roomService.requireMember(roomId, userId);
        if (request.active() == null) {
            throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
        }
        Instant now = Db.now();
        if (request.active()) {
            // Same code path as a real purchase: the caller pays, and locked photos are unlocked.
            ActivationResult result = subscriptionService.activate(
                    roomId, userId, "app_store", "dev", "dev-" + roomId, now.plus(DEV_PERIOD), now);
            if (result == ActivationResult.PAYER_HAS_OTHER_ROOM) {
                throw new ApiException(ErrorCode.ALREADY_SUBSCRIBED_ELSEWHERE, "이미 다른 방을 구독하고 있어요.");
            }
            if (result == ActivationResult.ROOM_HAS_OTHER_PAYER) {
                throw new ApiException(ErrorCode.ALREADY_SUBSCRIBED_ELSEWHERE, "이 방은 이미 다른 멤버가 구독하고 있어요.");
            }
        } else {
            // Straight to expired, skipping the grace period, so the free rules show immediately.
            jdbc.sql("""
                            UPDATE subscriptions SET status = 'expired', updated_at = :now
                             WHERE room_id = :roomId AND status IN ('active', 'grace')
                            """)
                    .param("now", Db.ts(now))
                    .param("roomId", roomId)
                    .update();
        }
        return subscriptionService.get(userId, roomId);
    }
}
