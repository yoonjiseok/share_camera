package com.sharecamera.subscription;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.auth.AuthInterceptor;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SubscriptionController {

    private final SubscriptionService subscriptionService;
    private final RevenueCatWebhookService webhookService;

    public SubscriptionController(SubscriptionService subscriptionService, RevenueCatWebhookService webhookService) {
        this.subscriptionService = subscriptionService;
        this.webhookService = webhookService;
    }

    @GetMapping("/v1/me/subscription")
    public MySubscriptionResponse mine(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        return subscriptionService.mine(userId);
    }

    @GetMapping("/v1/rooms/{roomId}/subscription")
    public RoomCoverageResponse roomCoverage(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return subscriptionService.roomCoverage(userId, roomId);
    }

    /** Called by RevenueCat, not by the app: authenticated by the shared Authorization header value. */
    @PostMapping("/v1/webhooks/revenuecat")
    @ResponseStatus(HttpStatus.OK)
    public void revenueCat(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody JsonNode body) {
        webhookService.handle(authorization, body);
    }
}
