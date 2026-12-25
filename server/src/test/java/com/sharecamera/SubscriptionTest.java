package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.subscription.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpMethod;

/**
 * Subscription decisions (CLAUDE.md "요금제 규칙"): driven by RevenueCat webhook events and by
 * time. Configured grace is 30 days, price 3,900 won.
 */
class SubscriptionTest extends IntegrationTest {

    @Autowired
    SubscriptionService subscriptionService;

    @Test
    void aRoomWithoutASubscriptionIsFree() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");

        Response subscription = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken());

        assertThat(subscription.status()).isEqualTo(200);
        assertThat(subscription.body().get("status").asText()).isEqualTo("none");
        assertThat(subscription.body().get("payerId").isNull()).isTrue();
        assertThat(subscription.body().get("mine").asBoolean()).isFalse();
        assertThat(subscription.body().get("currentPeriodEnd").isNull()).isTrue();
        assertThat(subscription.body().get("graceUntil").isNull()).isTrue();
        assertThat(subscription.body().get("priceKrw").asInt()).isEqualTo(3900);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isFalse();
        assertThat(get("/v1/rooms", owner.accessToken()).body().get("rooms").get(0).get("subscribed").asBoolean())
                .isFalse();
        assertError(get("/v1/rooms/" + roomId + "/subscription", outsider.accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void onePersonsPurchaseSubscribesTheWholeRoom() throws Exception {
        Session owner = newUser("방장");
        Session payer = newUser("결제자");
        String roomId = createRoom(owner, "우리 방");
        join(payer, roomId, owner);
        Instant periodEnd = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);

        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), payer.userId(), roomId, "txn-" + UUID.randomUUID(), periodEnd));

        assertThat(response.status()).isEqualTo(200);
        JsonNode forPayer = get("/v1/rooms/" + roomId + "/subscription", payer.accessToken()).body();
        assertThat(forPayer.get("status").asText()).isEqualTo("active");
        assertThat(forPayer.get("payerId").asText()).isEqualTo(payer.userId());
        assertThat(forPayer.get("mine").asBoolean()).isTrue();
        assertThat(Instant.parse(forPayer.get("currentPeriodEnd").asText())).isEqualTo(periodEnd);
        assertThat(forPayer.get("graceUntil").isNull()).isTrue();
        JsonNode forOwner = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(forOwner.get("status").asText()).isEqualTo("active");
        assertThat(forOwner.get("mine").asBoolean()).isFalse();
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isTrue();
        assertThat(get("/v1/rooms", owner.accessToken()).body().get("rooms").get(0).get("subscribed").asBoolean())
                .isTrue();
    }

    @Test
    void webhookNeedsTheSharedSecret() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String eventId = "evt-" + UUID.randomUUID();
        Map<String, Object> body = revenueCatEvent(
                "INITIAL_PURCHASE", eventId, owner.userId(), roomId, "txn-" + UUID.randomUUID(), Instant.now().plusSeconds(3600));

        assertError(callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", null, body), 401, "UNAUTHORIZED");
        assertError(callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", "wrong", body), 401, "UNAUTHORIZED");
        // A logged-in user's bearer token is not the webhook secret.
        assertError(
                callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", "Bearer " + owner.accessToken(), body),
                401,
                "UNAUTHORIZED");

        assertThat(eventRows(eventId)).isZero();
        assertThat(subscriptionStatus(roomId)).isNull();
        assertError(webhook(Map.of("api_version", "1.0")), 400, "VALIDATION");
    }

    @Test
    void theSameEventIsProcessedOnlyOnce() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = "txn-" + UUID.randomUUID();
        Instant periodEnd = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
        Map<String, Object> purchase =
                revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd);
        String purchaseId = (String) ((Map<?, ?>) purchase.get("event")).get("id");

        assertThat(webhook(purchase).status()).isEqualTo(200);
        assertThat(webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");

        // RevenueCat delivers the purchase again: it must not re-activate the subscription.
        assertThat(webhook(purchase).status()).isEqualTo(200);

        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");
        assertThat(eventRows(purchaseId)).isEqualTo(1);
        Map<String, Object> stored = jdbc.sql("SELECT * FROM subscription_events WHERE provider_event_id = :id")
                .param("id", purchaseId)
                .query()
                .singleRow();
        assertThat(stored.get("type")).isEqualTo("INITIAL_PURCHASE");
        assertThat(stored.get("processed_at")).isNotNull();
        assertThat(stored.get("payload").toString()).contains(storeRef);
    }

    @Test
    void renewalExtendsThePeriodEvenAfterThePayerLeftTheRoom() throws Exception {
        Session owner = newUser("방장");
        Session payer = newUser("결제자");
        String roomId = createRoom(owner, "우리 방");
        join(payer, roomId, owner);
        String storeRef = subscribe(payer, roomId);

        assertThat(post("/v1/rooms/" + roomId + "/leave", payer.accessToken(), null).status()).isEqualTo(204);

        // Leaving does not end it.
        JsonNode afterLeaving = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(afterLeaving.get("status").asText()).isEqualTo("active");
        assertThat(afterLeaving.get("payerId").asText()).isEqualTo(payer.userId());

        // The renewal carries no room: the subscription stays with the room it was bought for.
        Instant nextPeriodEnd = Instant.now().plus(Duration.ofDays(60)).truncatedTo(ChronoUnit.MILLIS);
        assertThat(webhook(revenueCatEvent("RENEWAL", "evt-" + UUID.randomUUID(), payer.userId(), null, storeRef, nextPeriodEnd))
                        .status())
                .isEqualTo(200);

        JsonNode renewed = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(renewed.get("status").asText()).isEqualTo("active");
        assertThat(Instant.parse(renewed.get("currentPeriodEnd").asText())).isEqualTo(nextPeriodEnd);
        assertThat(jdbc.sql("SELECT count(*) FROM subscriptions WHERE room_id = :roomId")
                        .param("roomId", UUID.fromString(roomId))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    @Test
    void cancellationKeepsThePaidPeriodAndExpirationStartsThirtyDaysOfGrace() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = "txn-" + UUID.randomUUID();
        Instant periodEnd = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
        webhook(revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd));

        // Turning off auto-renew ("해지") changes nothing until the paid period is over.
        assertThat(webhook(revenueCatEvent("CANCELLATION", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(subscriptionStatus(roomId)).isEqualTo("active");
        assertThat(webhook(revenueCatEvent("BILLING_ISSUE", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(subscriptionStatus(roomId)).isEqualTo("active");

        assertThat(webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, periodEnd))
                        .status())
                .isEqualTo(200);

        JsonNode grace = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(grace.get("status").asText()).isEqualTo("grace");
        assertThat(Instant.parse(grace.get("currentPeriodEnd").asText())).isEqualTo(periodEnd);
        assertThat(Instant.parse(grace.get("graceUntil").asText())).isEqualTo(periodEnd.plus(Duration.ofDays(30)));
        // During grace the free rules are not applied yet.
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isTrue();

        // Resubscribing during grace makes it active again.
        Instant newPeriodEnd = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
        webhook(revenueCatEvent("RENEWAL", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, newPeriodEnd));
        JsonNode active = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(active.get("status").asText()).isEqualTo("active");
        assertThat(active.get("graceUntil").isNull()).isTrue();
    }

    @Test
    void aLateExpirationOfAnEarlierPeriodDoesNotEndARenewedSubscription() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = "txn-" + UUID.randomUUID();
        Instant firstPeriodEnd = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        Instant secondPeriodEnd = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
        webhook(revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, firstPeriodEnd));
        webhook(revenueCatEvent("RENEWAL", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, secondPeriodEnd));

        webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), roomId, storeRef, firstPeriodEnd));

        assertThat(subscriptionStatus(roomId)).isEqualTo("active");
    }

    @Test
    void afterGraceTheFreeRulesApplyAgain() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startLimitedGathering(owner, roomId);
        String storeRef = subscribe(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String whileSubscribed = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(whileSubscribed)).isFalse();

        // Paid period over (past the 1 hour slack for late renewals): grace, limit still lifted.
        setPeriodEndAgo(storeRef, "2 hours");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isFalse();
        // One day short of 30 days of grace: still grace.
        setPeriodEndAgo(storeRef, "29 days");
        jdbc.sql("UPDATE subscriptions SET grace_until = current_period_end + interval '30 days' WHERE store_ref = :ref")
                .param("ref", storeRef)
                .update();
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");

        setPeriodEndAgo(storeRef, "31 days");
        jdbc.sql("UPDATE subscriptions SET grace_until = current_period_end + interval '30 days' WHERE store_ref = :ref")
                .param("ref", storeRef)
                .update();
        subscriptionService.runTransitions(Instant.now());

        JsonNode expired = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(expired.get("status").asText()).isEqualTo("expired");
        assertThat(expired.get("payerId").asText()).isEqualTo(owner.userId());
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isFalse();
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("photoLimit").asInt()).isEqualTo(100);
        // New uploads over the limit are locked again; photos uploaded while subscribed are not re-locked.
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isTrue();
        assertThat(photoLocked(whileSubscribed)).isFalse();
    }

    @Test
    void paidPeriodEndIsNotActedOnWithinTheSlackForLateRenewals() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = subscribe(owner, roomId);

        setPeriodEndAgo(storeRef, "30 minutes");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(roomId)).isEqualTo("active");

        setPeriodEndAgo(storeRef, "61 minutes");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");
        // Grace runs for the configured 30 days from the end of the paid period, not from the job run.
        assertThat(jdbc.sql("""
                                SELECT grace_until = current_period_end + interval '30 days'
                                  FROM subscriptions WHERE store_ref = :ref
                                """)
                        .param("ref", storeRef)
                        .query(Boolean.class)
                        .single())
                .isTrue();
    }

    @Test
    void onePersonPaysForOneRoomOnly() throws Exception {
        Session payer = newUser("결제자");
        String firstRoom = createRoom(payer, "첫 방");
        String secondRoom = createRoom(payer, "둘째 방");
        subscribe(payer, firstRoom);
        assertThat(get("/v1/rooms/" + secondRoom + "/subscription", payer.accessToken())
                        .body()
                        .get("subscribedElsewhere")
                        .asBoolean())
                .isTrue();
        assertThat(get("/v1/rooms/" + firstRoom + "/subscription", payer.accessToken())
                        .body()
                        .get("subscribedElsewhere")
                        .asBoolean())
                .isFalse();

        String eventId = "evt-" + UUID.randomUUID();
        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE", eventId, payer.userId(), secondRoom, "txn-" + UUID.randomUUID(), Instant.now().plusSeconds(3600)));

        // Answered with 200 so RevenueCat does not retry, but not applied and left for an operator.
        assertThat(response.status()).isEqualTo(200);
        assertThat(subscriptionStatus(secondRoom)).isNull();
        assertThat(get("/v1/rooms/" + secondRoom, payer.accessToken()).body().get("subscribed").asBoolean()).isFalse();
        assertThat(unprocessed(eventId)).isTrue();
        assertThat(subscriptionStatus(firstRoom)).isEqualTo("active");
    }

    @Test
    void aSubscribedRoomIsNotSubscribedASecondTimeByAnotherMember() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        subscribe(owner, roomId);

        String eventId = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent(
                "INITIAL_PURCHASE", eventId, friend.userId(), roomId, "txn-" + UUID.randomUUID(), Instant.now().plusSeconds(3600)));

        assertThat(unprocessed(eventId)).isTrue();
        JsonNode subscription = get("/v1/rooms/" + roomId + "/subscription", friend.accessToken()).body();
        assertThat(subscription.get("payerId").asText()).isEqualTo(owner.userId());
        assertThat(subscription.get("mine").asBoolean()).isFalse();
    }

    @Test
    void anotherMemberCanTakeOverARoomInGrace() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String firstRef = subscribe(owner, roomId);
        setPeriodEndAgo(firstRef, "2 hours");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(roomId)).isEqualTo("grace");

        subscribe(friend, roomId);

        JsonNode subscription = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(subscription.get("status").asText()).isEqualTo("active");
        assertThat(subscription.get("payerId").asText()).isEqualTo(friend.userId());
        assertThat(jdbc.sql("SELECT status FROM subscriptions WHERE store_ref = :ref")
                        .param("ref", firstRef)
                        .query(String.class)
                        .single())
                .isEqualTo("expired");
    }

    @Test
    void purchasesThatCannotBeTiedToARoomOfThePayerAreNotApplied() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        Instant periodEnd = Instant.now().plusSeconds(3600);

        String noRoom = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("INITIAL_PURCHASE", noRoom, owner.userId(), null, "txn-" + UUID.randomUUID(), periodEnd));
        String notMember = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("INITIAL_PURCHASE", notMember, outsider.userId(), roomId, "txn-" + UUID.randomUUID(), periodEnd));
        String unknownUser = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("INITIAL_PURCHASE", unknownUser, "$RCAnonymousID:abc", roomId, "txn-" + UUID.randomUUID(), periodEnd));
        String unknownRoom = "evt-" + UUID.randomUUID();
        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE", unknownRoom, owner.userId(), UUID.randomUUID().toString(), "txn-" + UUID.randomUUID(), periodEnd));

        assertThat(response.status()).isEqualTo(200);
        assertThat(subscriptionStatus(roomId)).isNull();
        for (String eventId : new String[] {noRoom, notMember, unknownUser, unknownRoom}) {
            assertThat(unprocessed(eventId)).isTrue();
        }

        // Events that need no action are recorded as processed: a test event, an unknown future type.
        String test = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("TEST", test, owner.userId(), null, "txn-" + UUID.randomUUID(), periodEnd));
        String future = "evt-" + UUID.randomUUID();
        assertThat(webhook(revenueCatEvent("SOME_FUTURE_TYPE", future, owner.userId(), null, "txn-" + UUID.randomUUID(), periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(unprocessed(test)).isFalse();
        assertThat(unprocessed(future)).isFalse();
    }

    @Test
    void databaseItselfAllowsOneValidSubscriptionPerRoomAndOneActivePerPayer() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        String otherRoom = createRoom(owner, "다른 방");
        join(friend, roomId, owner);
        subscribe(owner, roomId);

        assertThatThrownBy(() -> insertSubscription(roomId, friend.userId(), "active")).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> insertSubscription(roomId, friend.userId(), "grace")).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> insertSubscription(otherRoom, owner.userId(), "active"))
                .isInstanceOf(DuplicateKeyException.class);
        // Expired rows are history and do not conflict.
        insertSubscription(roomId, friend.userId(), "expired");
    }

    private void insertSubscription(String roomId, String payerId, String status) {
        jdbc.sql("""
                        INSERT INTO subscriptions (id, room_id, payer_id, store, product_id, store_ref, status,
                                                   current_period_end, grace_until, created_at, updated_at)
                        VALUES (:id, :roomId, :payerId, 'app_store', 'room_monthly', :storeRef, :status,
                                now(), now(), now(), now())
                        """)
                .param("id", UuidV7.generate())
                .param("roomId", UUID.fromString(roomId))
                .param("payerId", UUID.fromString(payerId))
                .param("storeRef", "txn-" + UUID.randomUUID())
                .param("status", status)
                .update();
    }

    private int eventRows(String eventId) {
        return jdbc.sql("SELECT count(*) FROM subscription_events WHERE provider_event_id = :id")
                .param("id", eventId)
                .query(Integer.class)
                .single();
    }

    private boolean unprocessed(String eventId) {
        return jdbc.sql("SELECT count(*) FROM subscription_events WHERE provider_event_id = :id AND processed_at IS NULL")
                        .param("id", eventId)
                        .query(Integer.class)
                        .single()
                == 1;
    }
}
