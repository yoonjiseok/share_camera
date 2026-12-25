package com.sharecamera.local;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.subscription.MySubscriptionResponse;
import com.sharecamera.subscription.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local browser preview only: switches the caller's own subscription on and off without a
 * store purchase, so the paywall flow can be tried. Exists solely with the "local" Spring
 * profile; without it this controller is not registered and the path answers 404.
 */
@RestController
@Profile("local")
public class LocalDevController {

    public record DevSubscriptionRequest(Boolean active) {}

    private static final Duration DEV_PERIOD = Duration.ofDays(30);
    private static final String DEV_STORE = "app_store";

    private final SubscriptionService subscriptionService;

    public LocalDevController(SubscriptionService subscriptionService) {
        this.subscriptionService = subscriptionService;
    }

    @PostMapping("/v1/dev/me/subscription")
    public MySubscriptionResponse setSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @RequestBody DevSubscriptionRequest request) {
        if (request.active() == null) {
            throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
        }
        Instant now = Db.now();
        String storeRef = "dev-" + userId;
        if (request.active()) {
            // Same code path as a real purchase: the caller's rooms become subscribed rooms.
            subscriptionService.activate(userId, DEV_STORE, "dev", storeRef, now.plus(DEV_PERIOD), now);
        } else {
            // Same code path as the store's expiration event: the free rules apply at once.
            subscriptionService.lapse(DEV_STORE, storeRef, null, now);
        }
        return subscriptionService.mine(userId);
    }
}
