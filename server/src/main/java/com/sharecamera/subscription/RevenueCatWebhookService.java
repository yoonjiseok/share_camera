package com.sharecamera.subscription;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.subscription.SubscriptionService.ActivationResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RevenueCat webhook (CLAUDE.md "결제 알림"): every event is stored in subscription_events
 * first, and an event id is processed at most once.
 *
 * Fields used from the event object: id, type, app_user_id (= our user id), store,
 * product_id, original_transaction_id, expiration_at_ms, and
 * subscriber_attributes.roomId.value (set by the app before the purchase).
 *
 * RevenueCat treats any non-200 response as a failure and retries, so events that can never
 * be applied (unknown user, no room, conflict) are answered with 200 and left unprocessed
 * (processed_at NULL) for an operator to look at.
 */
@Service
public class RevenueCatWebhookService {

    private static final Logger log = LoggerFactory.getLogger(RevenueCatWebhookService.class);

    /** Events after which the subscription is paid up to expiration_at_ms. */
    private static final Set<String> ACTIVATING_TYPES =
            Set.of("INITIAL_PURCHASE", "RENEWAL", "UNCANCELLATION", "SUBSCRIPTION_EXTENDED", "REFUND_REVERSED");

    private static final String ROOM_ATTRIBUTE = "roomId";

    private enum Outcome {
        APPLIED,
        /** Nothing to do for this event; it still counts as processed. */
        IGNORED,
        /** Could not be applied; stays unprocessed. */
        NEEDS_ATTENTION
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final SubscriptionService subscriptionService;
    private final String expectedAuthorization;

    public RevenueCatWebhookService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            SubscriptionService subscriptionService,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.subscriptionService = subscriptionService;
        this.expectedAuthorization = properties.subscription().revenuecatWebhookAuth();
    }

    public void handle(String authorization, JsonNode body) {
        requireAuthorized(authorization);

        JsonNode event = body == null ? null : body.get("event");
        String eventId = text(event, "id");
        String type = text(event, "type");
        if (eventId == null || type == null) {
            throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
        }

        // Stored (and committed) before processing, so a failed attempt keeps the raw event.
        jdbc.sql("""
                        INSERT INTO subscription_events (id, provider_event_id, type, payload, received_at)
                        VALUES (:id, :eventId, :type, CAST(:payload AS jsonb), :now)
                        ON CONFLICT (provider_event_id) DO NOTHING
                        """)
                .param("id", UuidV7.generate())
                .param("eventId", eventId)
                .param("type", type)
                .param("payload", body.toString())
                .param("now", Db.ts(Db.now()))
                .update();

        tx.executeWithoutResult(status -> {
            // The row lock makes concurrent deliveries of the same event wait for each other;
            // the second one then finds the event processed and does nothing.
            boolean unprocessed = !jdbc.sql("""
                            SELECT id FROM subscription_events
                             WHERE provider_event_id = :eventId AND processed_at IS NULL
                             FOR UPDATE
                            """)
                    .param("eventId", eventId)
                    .query((rs, n) -> Db.uuid(rs, "id"))
                    .list()
                    .isEmpty();
            if (!unprocessed) {
                return;
            }
            Instant now = Db.now();
            Outcome outcome = apply(eventId, type, event, now);
            if (outcome != Outcome.NEEDS_ATTENTION) {
                jdbc.sql("UPDATE subscription_events SET processed_at = :now WHERE provider_event_id = :eventId")
                        .param("now", Db.ts(now))
                        .param("eventId", eventId)
                        .update();
            }
        });
    }

    private Outcome apply(String eventId, String type, JsonNode event, Instant now) {
        boolean activating = ACTIVATING_TYPES.contains(type);
        boolean expiration = type.equals("EXPIRATION");
        if (!activating && !expiration) {
            // CANCELLATION (auto-renew off, or refund), BILLING_ISSUE, TEST, ...: the paid period is
            // unchanged; the end of the subscription arrives as EXPIRATION or by time.
            return Outcome.IGNORED;
        }

        String store = switch (String.valueOf(text(event, "store"))) {
            case "APP_STORE" -> "app_store";
            case "PLAY_STORE" -> "play_store";
            default -> null;
        };
        String storeRef = text(event, "original_transaction_id");
        if (store == null || storeRef == null) {
            log.warn("RevenueCat event {} ({}) ignored: unsupported store or no original transaction id", eventId, type);
            return Outcome.IGNORED;
        }
        Instant periodEnd = instant(event, "expiration_at_ms");

        if (expiration) {
            return subscriptionService.lapse(store, storeRef, periodEnd, now) ? Outcome.APPLIED : Outcome.IGNORED;
        }

        UUID payerId = uuid(text(event, "app_user_id"));
        String productId = text(event, "product_id");
        if (payerId == null || productId == null || periodEnd == null) {
            return needsAttention(eventId, type, "missing or malformed app_user_id / product_id / expiration_at_ms");
        }
        UUID roomId = uuid(text(event.path("subscriber_attributes").path(ROOM_ATTRIBUTE), "value"));

        ActivationResult result =
                subscriptionService.activate(roomId, payerId, store, productId, storeRef, periodEnd, now);
        return switch (result) {
            case ACTIVATED, RENEWED -> Outcome.APPLIED;
            default -> needsAttention(eventId, type, result.name());
        };
    }

    private static Outcome needsAttention(String eventId, String type, String reason) {
        log.warn("RevenueCat event {} ({}) needs attention: {}", eventId, type, reason);
        return Outcome.NEEDS_ATTENTION;
    }

    private void requireAuthorized(String authorization) {
        boolean configured = expectedAuthorization != null && !expectedAuthorization.isBlank();
        if (!configured
                || authorization == null
                || !MessageDigest.isEqual(
                        authorization.getBytes(StandardCharsets.UTF_8),
                        expectedAuthorization.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "인증에 실패했어요.");
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text.isBlank() ? null : text;
    }

    private static Instant instant(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isNumber() ? Instant.ofEpochMilli(value.asLong()) : null;
    }

    private static UUID uuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
