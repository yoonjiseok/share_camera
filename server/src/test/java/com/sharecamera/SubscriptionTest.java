package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.subscription.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpMethod;

/**
 * Subscription decisions (CLAUDE.md "요금제 규칙"): a subscription belongs to a person, and a
 * room is a subscribed room while one of its current members has an active subscription.
 * Driven by RevenueCat webhook events and by time. Configured: grace after a room's
 * coverage ended 30 days, price 3,900 won, slack for late renewals 1 hour.
 */
class SubscriptionTest extends IntegrationTest {

    @Autowired
    SubscriptionService subscriptionService;

    @Test
    void withoutASubscriberTheRoomIsFree() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");

        JsonNode mine = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("none");
        assertThat(mine.get("currentPeriodEnd").isNull()).isTrue();
        assertThat(mine.get("priceKrw").asInt()).isEqualTo(3900);
        assertThat(mine.get("freeRetentionDays").asInt()).isEqualTo(30);
        assertThat(mine.get("lockRetentionDays").asInt()).isEqualTo(30);
        assertThat(mine.get("graceDays").asInt()).isEqualTo(30);

        Response coverage = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken());
        assertThat(coverage.status()).isEqualTo(200);
        assertThat(coverage.body().get("subscribed").asBoolean()).isFalse();
        assertThat(coverage.body().get("coveredByMe").asBoolean()).isFalse();
        assertThat(coverage.body().get("subscriberIds")).isEmpty();
        assertThat(coverage.body().get("coverageEndedAt").isNull()).isTrue();
        assertThat(coverage.body().get("retentionUntil").isNull()).isTrue();
        assertThat(coverage.body().get("priceKrw").asInt()).isEqualTo(3900);
        assertThat(coverage.body().get("freeRetentionDays").asInt()).isEqualTo(30);
        assertThat(coverage.body().get("lockRetentionDays").asInt()).isEqualTo(30);
        assertThat(coverage.body().get("graceDays").asInt()).isEqualTo(30);
        assertThat(roomSubscribed(owner, roomId)).isFalse();
        assertThat(get("/v1/rooms", owner.accessToken()).body().get("rooms").get(0).get("subscribed").asBoolean())
                .isFalse();
        assertError(get("/v1/rooms/" + roomId + "/subscription", outsider.accessToken()), 403, "FORBIDDEN");
        assertError(get("/v1/me/subscription", null), 401, "UNAUTHORIZED");
    }

    @Test
    void onePersonsSubscriptionCoversEveryRoomTheyAreIn() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        Session stranger = newUser("남");
        String sharedRoom = createRoom(owner, "같이 쓰는 방");
        join(subscriber, sharedRoom, owner);
        String ownRoom = createRoom(subscriber, "구독자의 방");
        String ownersOtherRoom = createRoom(owner, "방장만 있는 방");
        String strangersRoom = createRoom(stranger, "남의 방");
        Instant periodEnd = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);

        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), subscriber.userId(), "txn-" + UUID.randomUUID(), periodEnd));

        assertThat(response.status()).isEqualTo(200);
        JsonNode mine = get("/v1/me/subscription", subscriber.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("active");
        assertThat(Instant.parse(mine.get("currentPeriodEnd").asText())).isEqualTo(periodEnd);
        // The other member did not subscribe, but their room with the subscriber is covered.
        assertThat(get("/v1/me/subscription", owner.accessToken()).body().get("status").asText()).isEqualTo("none");
        JsonNode forSubscriber = get("/v1/rooms/" + sharedRoom + "/subscription", subscriber.accessToken()).body();
        assertThat(forSubscriber.get("subscribed").asBoolean()).isTrue();
        assertThat(forSubscriber.get("coveredByMe").asBoolean()).isTrue();
        assertThat(ids(forSubscriber.get("subscriberIds"))).containsExactly(subscriber.userId());
        assertThat(forSubscriber.get("coverageEndedAt").isNull()).isTrue();
        assertThat(forSubscriber.get("retentionUntil").isNull()).isTrue();
        JsonNode forOwner = get("/v1/rooms/" + sharedRoom + "/subscription", owner.accessToken()).body();
        assertThat(forOwner.get("subscribed").asBoolean()).isTrue();
        assertThat(forOwner.get("coveredByMe").asBoolean()).isFalse();
        assertThat(roomSubscribed(owner, sharedRoom)).isTrue();
        assertThat(roomSubscribed(subscriber, ownRoom)).isTrue();
        // No payment per room: a room made afterwards is covered as well.
        assertThat(roomSubscribed(subscriber, createRoom(subscriber, "나중에 만든 방"))).isTrue();
        // Rooms without the subscriber are not.
        assertThat(roomSubscribed(owner, ownersOtherRoom)).isFalse();
        assertThat(roomSubscribed(stranger, strangersRoom)).isFalse();
        assertThat(get("/v1/rooms", owner.accessToken()).body().get("rooms"))
                .extracting(room -> room.get("subscribed").asBoolean())
                .containsExactlyInAnyOrder(true, false);
    }

    @Test
    void subscribingUnlocksTheLockedPhotosOfAllTheSubscribersRoomsAndOnlyThose() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        String firstRoom = createRoom(owner, "첫 방");
        String secondRoom = createRoom(owner, "둘째 방");
        String roomWithoutSubscriber = createRoom(owner, "구독자 없는 방");
        join(subscriber, firstRoom, owner);
        join(subscriber, secondRoom, owner);
        String lockedInFirst = lockedPhoto(owner, firstRoom);
        String lockedInSecond = lockedPhoto(owner, secondRoom);
        String lockedElsewhere = lockedPhoto(owner, roomWithoutSubscriber);

        subscribe(subscriber);

        assertThat(photoLocked(lockedInFirst)).isFalse();
        assertThat(photoLocked(lockedInSecond)).isFalse();
        assertThat(photoRow(lockedInFirst).get("lock_expires_at")).isNull();
        assertThat(photoLocked(lockedElsewhere)).isTrue();
    }

    @Test
    void aSubscriberJoiningARoomUnlocksItsLockedPhotos() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        Session freeFriend = newUser("무료 친구");
        String roomId = createRoom(owner, "우리 방");
        String locked = lockedPhoto(owner, roomId);
        String gatheringId = photoRow(locked).get("gathering_id").toString();
        subscribe(subscriber);

        // A member without a subscription changes nothing.
        join(freeFriend, roomId, owner);
        assertThat(photoLocked(locked)).isTrue();
        assertThat(roomSubscribed(owner, roomId)).isFalse();

        join(subscriber, roomId, owner);

        assertThat(photoLocked(locked)).isFalse();
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(get("/v1/photos/" + locked + "/original-url", freeFriend.accessToken()).status()).isEqualTo(200);
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("photoLimit").isNull()).isTrue();
        assertThat(detail.get("lockedCount").asInt()).isZero();
        // And nothing new gets locked: not even beyond 100 photos in a new gathering.
        String nextGathering = startGathering(owner, roomId);
        seedReadyPhotos(nextGathering, owner, 100);
        assertThat(uploadPhoto(owner, nextGathering).get("locked").asBoolean()).isFalse();
        assertThat(get("/v1/gatherings/" + nextGathering, owner.accessToken()).body().get("photoLimit").isNull())
                .isTrue();
    }

    @Test
    void aSubscriberComingBackToARoomTheyLeftCoversItAgain() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        String roomId = createRoom(owner, "우리 방");
        join(subscriber, roomId, owner);
        subscribe(subscriber, roomId);
        post("/v1/rooms/" + roomId + "/leave", subscriber.accessToken(), null);
        assertThat(coverageEndedAt(roomId)).isNotNull();
        String lockedMeanwhile = lockedPhoto(owner, roomId);

        join(subscriber, roomId, owner);

        assertThat(photoLocked(lockedMeanwhile)).isFalse();
        assertThat(coverageEndedAt(roomId)).isNull();
        assertThat(roomSubscribed(owner, roomId)).isTrue();
    }

    @Test
    void webhookNeedsTheSharedSecret() throws Exception {
        Session owner = newUser("방장");
        String eventId = "evt-" + UUID.randomUUID();
        Map<String, Object> body = revenueCatEvent(
                "INITIAL_PURCHASE", eventId, owner.userId(), "txn-" + UUID.randomUUID(), Instant.now().plusSeconds(3600));

        assertError(callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", null, body), 401, "UNAUTHORIZED");
        assertError(callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", "wrong", body), 401, "UNAUTHORIZED");
        // A logged-in user's bearer token is not the webhook secret.
        assertError(
                callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", "Bearer " + owner.accessToken(), body),
                401,
                "UNAUTHORIZED");

        assertThat(eventRows(eventId)).isZero();
        assertThat(subscriptionStatus(owner)).isNull();
        assertError(webhook(Map.of("api_version", "1.0")), 400, "VALIDATION");
    }

    @Test
    void theSameEventIsProcessedOnlyOnce() throws Exception {
        Session owner = newUser("방장");
        String storeRef = "txn-" + UUID.randomUUID();
        Instant periodEnd = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
        Map<String, Object> purchase =
                revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, periodEnd);
        String purchaseId = (String) ((Map<?, ?>) purchase.get("event")).get("id");

        assertThat(webhook(purchase).status()).isEqualTo(200);
        assertThat(webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(subscriptionStatus(owner)).isEqualTo("expired");

        // RevenueCat delivers the purchase again: it must not re-activate the subscription.
        assertThat(webhook(purchase).status()).isEqualTo(200);

        assertThat(subscriptionStatus(owner)).isEqualTo("expired");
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
    void renewalExtendsThePeriodAndCancellationKeepsItUntilItEnds() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = subscribe(owner, roomId);

        Instant nextPeriodEnd = Instant.now().plus(Duration.ofDays(60)).truncatedTo(ChronoUnit.MILLIS);
        assertThat(webhook(revenueCatEvent("RENEWAL", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, nextPeriodEnd))
                        .status())
                .isEqualTo(200);

        JsonNode renewed = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(renewed.get("status").asText()).isEqualTo("active");
        assertThat(Instant.parse(renewed.get("currentPeriodEnd").asText())).isEqualTo(nextPeriodEnd);
        assertThat(subscriptionRows(owner)).isEqualTo(1);

        // Turning off auto-renew ("해지") or a billing problem changes nothing until the paid period is over.
        for (String type : List.of("CANCELLATION", "BILLING_ISSUE")) {
            assertThat(webhook(revenueCatEvent(type, "evt-" + UUID.randomUUID(), owner.userId(), storeRef, nextPeriodEnd))
                            .status())
                    .isEqualTo(200);
            assertThat(subscriptionStatus(owner)).isEqualTo("active");
        }
        assertThat(roomSubscribed(owner, roomId)).isTrue();
    }

    @Test
    void whenThePaidPeriodEndsTheFreeRulesApplyAtOnceToNewUploadsOnly() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        String storeRef = "txn-" + UUID.randomUUID();
        Instant periodEnd = Instant.now().minusSeconds(5).truncatedTo(ChronoUnit.MILLIS);
        webhook(revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, periodEnd));
        seedReadyPhotos(gatheringId, owner, 100);
        String whileSubscribed = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(whileSubscribed)).isFalse();
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoLimit").isNull()).isTrue();
        Instant before = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertThat(webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, periodEnd))
                        .status())
                .isEqualTo(200);

        JsonNode mine = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("expired");
        assertThat(Instant.parse(mine.get("currentPeriodEnd").asText())).isEqualTo(periodEnd);
        // The room is no longer a subscribed room, from now.
        JsonNode coverage = get("/v1/rooms/" + roomId + "/subscription", friend.accessToken()).body();
        assertThat(coverage.get("subscribed").asBoolean()).isFalse();
        assertThat(coverage.get("subscriberIds")).isEmpty();
        Instant endedAt = Instant.parse(coverage.get("coverageEndedAt").asText());
        assertThat(endedAt).isBetween(before, Instant.now());
        assertThat(Instant.parse(coverage.get("retentionUntil").asText())).isEqualTo(endedAt.plus(Duration.ofDays(30)));
        assertThat(roomSubscribed(friend, roomId)).isFalse();
        // New uploads follow the free rules at once; the app sees the limit again.
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoLimit").asInt())
                .isEqualTo(100);
        JsonNode lockedNow = uploadPhoto(owner, gatheringId);
        assertThat(lockedNow.get("locked").asBoolean()).isTrue();
        assertThat(Instant.parse(lockedNow.get("lockExpiresAt").asText()))
                .isBetween(Instant.now().plus(Duration.ofDays(29)), Instant.now().plus(Duration.ofDays(31)));
        assertError(
                get("/v1/photos/" + lockedNow.get("id").asText() + "/original-url", friend.accessToken()), 403, "PHOTO_LOCKED");
        // Photos uploaded while the room was subscribed are not locked afterwards and stay downloadable.
        assertThat(photoLocked(whileSubscribed)).isFalse();
        assertThat(get("/v1/photos/" + whileSubscribed + "/original-url", friend.accessToken()).status()).isEqualTo(200);

        // Subscribing again makes it a subscribed room again and unlocks what was locked meanwhile.
        webhook(revenueCatEvent(
                "RENEWAL", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, Instant.now().plus(Duration.ofDays(30))));
        assertThat(subscriptionStatus(owner)).isEqualTo("active");
        assertThat(photoLocked(lockedNow.get("id").asText())).isFalse();
        JsonNode again = get("/v1/rooms/" + roomId + "/subscription", friend.accessToken()).body();
        assertThat(again.get("subscribed").asBoolean()).isTrue();
        assertThat(again.get("coverageEndedAt").isNull()).isTrue();
        assertThat(again.get("retentionUntil").isNull()).isTrue();
        assertThat(subscriptionRows(owner)).isEqualTo(1);
    }

    @Test
    void aLateExpirationOfAnEarlierPeriodDoesNotEndARenewedSubscription() throws Exception {
        Session owner = newUser("방장");
        String storeRef = "txn-" + UUID.randomUUID();
        Instant firstPeriodEnd = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        Instant secondPeriodEnd = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.MILLIS);
        webhook(revenueCatEvent("INITIAL_PURCHASE", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, firstPeriodEnd));
        webhook(revenueCatEvent("RENEWAL", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, secondPeriodEnd));

        webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, firstPeriodEnd));

        assertThat(subscriptionStatus(owner)).isEqualTo("active");
    }

    @Test
    void thePeriodEndIsActedOnByTimeButNotWithinTheSlackForLateRenewals() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = subscribe(owner, roomId);

        // Configured slack is 1 hour.
        setPeriodEndAgo(storeRef, "30 minutes");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(owner)).isEqualTo("active");
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNull();

        setPeriodEndAgo(storeRef, "61 minutes");
        subscriptionService.runTransitions(Instant.now());

        assertThat(subscriptionStatus(owner)).isEqualTo("expired");
        assertThat(roomSubscribed(owner, roomId)).isFalse();
        assertThat(coverageEndedAt(roomId)).isNotNull();
        // Running again changes nothing, in particular not the time the coverage ended.
        Instant endedAt = coverageEndedAt(roomId);
        subscriptionService.runTransitions(Instant.now().plus(Duration.ofHours(5)));
        assertThat(coverageEndedAt(roomId)).isEqualTo(endedAt);
    }

    @Test
    void aRoomStaysSubscribedWhileAnotherSubscriberIsInIt() throws Exception {
        Session first = newUser("첫 구독자");
        Session second = newUser("둘째 구독자");
        String roomId = createRoom(first, "우리 방");
        join(second, roomId, first);
        String firstRef = subscribe(first, roomId);
        subscribe(second, roomId);
        assertThat(ids(get("/v1/rooms/" + roomId + "/subscription", first.accessToken()).body().get("subscriberIds")))
                .containsExactly(first.userId(), second.userId());

        // The first subscriber's period ends: the second still covers the room.
        // No expiry time in the event: the period ends now.
        webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), first.userId(), firstRef, null));
        JsonNode coverage = get("/v1/rooms/" + roomId + "/subscription", first.accessToken()).body();
        assertThat(coverage.get("subscribed").asBoolean()).isTrue();
        assertThat(coverage.get("coveredByMe").asBoolean()).isFalse();
        assertThat(ids(coverage.get("subscriberIds"))).containsExactly(second.userId());
        assertThat(coverageEndedAt(roomId)).isNull();

        // The second subscriber leaves: nobody is left.
        assertThat(post("/v1/rooms/" + roomId + "/leave", second.accessToken(), null).status()).isEqualTo(204);
        assertThat(roomSubscribed(first, roomId)).isFalse();
        assertThat(coverageEndedAt(roomId)).isNotNull();
    }

    @Test
    void aSubscriberLeavingEndsTheRoomsCoverageButNotTheirSubscription() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        Session freeFriend = newUser("무료 친구");
        String roomId = createRoom(owner, "우리 방");
        String otherRoom = createRoom(subscriber, "구독자의 다른 방");
        join(subscriber, roomId, owner);
        join(freeFriend, roomId, owner);
        subscribe(subscriber, roomId);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String whileSubscribed = uploadPhoto(owner, gatheringId).get("id").asText();

        // A member without a subscription leaving changes nothing.
        post("/v1/rooms/" + roomId + "/leave", freeFriend.accessToken(), null);
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNull();

        assertThat(post("/v1/rooms/" + roomId + "/leave", subscriber.accessToken(), null).status()).isEqualTo(204);

        assertThat(roomSubscribed(owner, roomId)).isFalse();
        assertThat(coverageEndedAt(roomId)).isNotNull();
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isTrue();
        assertThat(photoLocked(whileSubscribed)).isFalse();
        // The person is still subscribed, and so are their other rooms.
        assertThat(subscriptionStatus(subscriber)).isEqualTo("active");
        assertThat(roomSubscribed(subscriber, otherRoom)).isTrue();
        assertThat(coverageEndedAt(otherRoom)).isNull();
    }

    @Test
    void aSubscriberWithdrawingEndsTheCoverageOfTheirRooms() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독자");
        String roomId = createRoom(owner, "우리 방");
        join(subscriber, roomId, owner);
        subscribe(subscriber, roomId);

        assertThat(delete("/v1/me", subscriber.accessToken(), null).status()).isEqualTo(204);

        JsonNode coverage = get("/v1/rooms/" + roomId + "/subscription", owner.accessToken()).body();
        assertThat(coverage.get("subscribed").asBoolean()).isFalse();
        assertThat(coverage.get("subscriberIds")).isEmpty();
        assertThat(coverage.get("coverageEndedAt").isNull()).isFalse();
    }

    @Test
    void aRoomThatNeverHadASubscriberHasNoCoverageEnd() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);

        post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null);
        subscriptionService.runTransitions(Instant.now());

        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void purchasesOfUnknownOrWithdrawnUsersAreKeptUnprocessed() throws Exception {
        Session withdrawn = newUser("탈퇴한 사람");
        assertThat(delete("/v1/me", withdrawn.accessToken(), null).status()).isEqualTo(204);
        Instant periodEnd = Instant.now().plusSeconds(3600);

        String anonymous = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("INITIAL_PURCHASE", anonymous, "$RCAnonymousID:abc", "txn-" + UUID.randomUUID(), periodEnd));
        String unknownUser = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent(
                "INITIAL_PURCHASE", unknownUser, UUID.randomUUID().toString(), "txn-" + UUID.randomUUID(), periodEnd));
        String withdrawnUser = "evt-" + UUID.randomUUID();
        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE", withdrawnUser, withdrawn.userId(), "txn-" + UUID.randomUUID(), periodEnd));

        // Answered with 200 so RevenueCat does not retry, but not applied and left for an operator.
        assertThat(response.status()).isEqualTo(200);
        for (String eventId : new String[] {anonymous, unknownUser, withdrawnUser}) {
            assertThat(unprocessed(eventId)).isTrue();
        }
        assertThat(subscriptionStatus(withdrawn)).isNull();

        // Events that need no action are recorded as processed: a test event, an unknown future type.
        Session owner = newUser("방장");
        String test = "evt-" + UUID.randomUUID();
        webhook(revenueCatEvent("TEST", test, owner.userId(), "txn-" + UUID.randomUUID(), periodEnd));
        String future = "evt-" + UUID.randomUUID();
        assertThat(webhook(revenueCatEvent("SOME_FUTURE_TYPE", future, owner.userId(), "txn-" + UUID.randomUUID(), periodEnd))
                        .status())
                .isEqualTo(200);
        assertThat(unprocessed(test)).isFalse();
        assertThat(unprocessed(future)).isFalse();
        assertThat(subscriptionStatus(owner)).isNull();
    }

    @Test
    void aSecondStoreSubscriptionOfTheSamePersonTakesThePlaceOfTheFirst() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        subscribe(owner, roomId);
        String secondRef = "txn-" + UUID.randomUUID();
        Instant secondEnd = Instant.now().plus(Duration.ofDays(45)).truncatedTo(ChronoUnit.MILLIS);
        String eventId = "evt-" + UUID.randomUUID();

        // Bought again, e.g. on another phone: applied, not rejected.
        assertThat(webhook(revenueCatEvent("INITIAL_PURCHASE", eventId, owner.userId(), secondRef, secondEnd)).status())
                .isEqualTo(200);

        assertThat(unprocessed(eventId)).isFalse();
        assertThat(subscriptionRows(owner)).isEqualTo(2);
        assertThat(activeRows(owner)).isEqualTo(1);
        JsonNode mine = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("active");
        assertThat(Instant.parse(mine.get("currentPeriodEnd").asText())).isEqualTo(secondEnd);
        // The room was subscribed throughout.
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void databaseItselfAllowsOneActiveSubscriptionPerPerson() throws Exception {
        Session owner = newUser("방장");
        subscribe(owner);

        assertThatThrownBy(() -> insertSubscription(owner.userId(), "active")).isInstanceOf(DuplicateKeyException.class);
        // The per-room model's grace status no longer exists.
        assertThatThrownBy(() -> insertSubscription(owner.userId(), "grace"))
                .isInstanceOf(DataIntegrityViolationException.class);
        // Expired rows are history and do not conflict.
        insertSubscription(owner.userId(), "expired");
    }

    /** A photo over the free limit in a new limited gathering of the room. */
    private String lockedPhoto(Session member, String roomId) throws Exception {
        String gatheringId = startLimitedGathering(member, roomId);
        seedReadyPhotos(gatheringId, member, 100);
        String photoId = uploadPhoto(member, gatheringId).get("id").asText();
        assertThat(photoLocked(photoId)).isTrue();
        endGathering(member, gatheringId);
        return photoId;
    }

    private static List<String> ids(JsonNode array) {
        List<String> ids = new ArrayList<>();
        array.forEach(node -> ids.add(node.asText()));
        return ids;
    }

    private void insertSubscription(String userId, String status) {
        jdbc.sql("""
                        INSERT INTO subscriptions (id, user_id, store, product_id, store_ref, status,
                                                   current_period_end, created_at, updated_at)
                        VALUES (:id, :userId, 'app_store', 'monthly', :storeRef, :status, now(), now(), now())
                        """)
                .param("id", UuidV7.generate())
                .param("userId", UUID.fromString(userId))
                .param("storeRef", "txn-" + UUID.randomUUID())
                .param("status", status)
                .update();
    }

    private int subscriptionRows(Session user) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :userId")
                .param("userId", UUID.fromString(user.userId()))
                .query(Integer.class)
                .single();
    }

    private int activeRows(Session user) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE user_id = :userId AND status = 'active'")
                .param("userId", UUID.fromString(user.userId()))
                .query(Integer.class)
                .single();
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
