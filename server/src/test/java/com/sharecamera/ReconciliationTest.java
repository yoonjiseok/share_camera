package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.subscription.RemoteRevenueCatClient;
import com.sharecamera.subscription.RevenueCatClient.StoreSubscription;
import com.sharecamera.subscription.SubscriptionReconciler;
import com.sharecamera.subscription.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A missed RevenueCat webhook must not end a paying person's subscription: subscriptions at
 * or past their period end are re-checked against RevenueCat's REST API (stubbed here).
 * Configured: slack for late renewals 1 hour, expired subscriptions re-checked for 3 days.
 */
class ReconciliationTest extends IntegrationTest {

    @Autowired
    SubscriptionReconciler reconciler;

    @Autowired
    SubscriptionService subscriptionService;

    @AfterEach
    void resetStub() {
        revenueCat.enabled = true;
        revenueCat.unreachableFor.clear();
    }

    @Test
    void aMissedRenewalIsPickedUpBeforeTheSubscriptionExpires() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = subscribe(owner, roomId);
        setPeriodEndAgo(storeRef, "10 minutes");
        Instant renewedUntil = Instant.now().plus(Duration.ofDays(30)).truncatedTo(ChronoUnit.SECONDS);
        revenueCat.byAppUserId.put(owner.userId(), new StoreSubscription("app_store", renewedUntil));

        reconciler.reconcile(Instant.now());

        JsonNode mine = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("active");
        assertThat(Instant.parse(mine.get("currentPeriodEnd").asText())).isEqualTo(renewedUntil);
        // The hourly expiry then finds nothing to end.
        subscriptionService.runTransitions(Instant.now().plus(Duration.ofHours(2)));
        assertThat(subscriptionStatus(owner)).isEqualTo("active");
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void aSubscriptionThatAlreadyExpiredIsReactivatedAndTheRoomsPhotosUnlocked() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startLimitedGathering(owner, roomId);
        String storeRef = subscribe(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        // The renewal webhook never arrived: the subscription expired and a new photo was locked.
        setPeriodEndAgo(storeRef, "2 hours");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(owner)).isEqualTo("expired");
        String lockedMeanwhile = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(lockedMeanwhile)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNotNull();
        revenueCat.byAppUserId.put(
                owner.userId(), new StoreSubscription("app_store", Instant.now().plus(Duration.ofDays(29))));

        reconciler.reconcile(Instant.now());

        assertThat(subscriptionStatus(owner)).isEqualTo("active");
        assertThat(photoLocked(lockedMeanwhile)).isFalse();
        assertThat(roomSubscribed(owner, roomId)).isTrue();
        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void anExpiryConfirmedByRevenueCatEndsTheSubscriptionLikeTheExpirationEvent() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String storeRef = subscribe(owner, roomId);
        setPeriodEndAgo(storeRef, "3 hours");
        Instant expiredAt = periodEnd(storeRef);
        revenueCat.byAppUserId.put(owner.userId(), new StoreSubscription("app_store", expiredAt));

        reconciler.reconcile(Instant.now());

        JsonNode mine = get("/v1/me/subscription", owner.accessToken()).body();
        assertThat(mine.get("status").asText()).isEqualTo("expired");
        assertThat(Instant.parse(mine.get("currentPeriodEnd").asText())).isEqualTo(expiredAt);
        assertThat(roomSubscribed(owner, roomId)).isFalse();
        assertThat(coverageEndedAt(roomId)).isNotNull();
    }

    @Test
    void aJustEndedPeriodIsNotEndedWithinTheSlackForLateRenewals() throws Exception {
        Session owner = newUser("방장");
        String storeRef = subscribe(owner);
        setPeriodEndAgo(storeRef, "10 minutes");
        revenueCat.byAppUserId.put(owner.userId(), new StoreSubscription("app_store", periodEnd(storeRef)));

        reconciler.reconcile(Instant.now());

        assertThat(revenueCat.asked).contains(owner.userId());
        assertThat(subscriptionStatus(owner)).isEqualTo("active");
    }

    @Test
    void onlySubscriptionsAtOrPastTheirPeriodEndAreAskedAbout() throws Exception {
        Session running = newUser("구독 중");
        Session longExpired = newUser("오래전 만료");
        Session resubscribed = newUser("다시 구독");
        subscribe(running);
        String expiredRef = subscribe(longExpired);
        jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', current_period_end = now() - interval '4 days'
                         WHERE store_ref = :ref
                        """)
                .param("ref", expiredRef)
                .update();
        // An expired subscription of someone who has an active one again is history.
        String oldRef = subscribe(resubscribed);
        jdbc.sql("""
                        UPDATE subscriptions SET status = 'expired', current_period_end = now() - interval '1 day'
                         WHERE store_ref = :ref
                        """)
                .param("ref", oldRef)
                .update();
        subscribe(resubscribed);

        reconciler.reconcile(Instant.now());

        assertThat(revenueCat.asked).doesNotContain(running.userId(), longExpired.userId(), resubscribed.userId());
    }

    @Test
    void unknownAtRevenueCatOrUnreachableChangesNothingAndDoesNotStopTheOthers() throws Exception {
        Session unknown = newUser("모르는 구독");
        Session otherStore = newUser("다른 스토어");
        Session unreachable = newUser("연결 실패");
        Session renewed = newUser("갱신됨");
        setPeriodEndAgo(subscribe(unknown), "40 minutes");
        setPeriodEndAgo(subscribe(otherStore), "30 minutes");
        setPeriodEndAgo(subscribe(unreachable), "20 minutes");
        String renewedRef = subscribe(renewed);
        setPeriodEndAgo(renewedRef, "10 minutes");
        revenueCat.unreachableFor.add(unreachable.userId());
        // Reported for another store than the one the subscription was bought in: not ours to apply.
        revenueCat.byAppUserId.put(
                otherStore.userId(), new StoreSubscription("play_store", Instant.now().plus(Duration.ofDays(30))));
        revenueCat.byAppUserId.put(
                renewed.userId(), new StoreSubscription("app_store", Instant.now().plus(Duration.ofDays(30))));

        reconciler.reconcile(Instant.now());

        assertThat(revenueCat.asked)
                .contains(unknown.userId(), otherStore.userId(), unreachable.userId(), renewed.userId());
        assertThat(periodEnd(renewedRef)).isAfter(Instant.now().plus(Duration.ofDays(29)));
        for (Session unchanged : new Session[] {unknown, otherStore, unreachable}) {
            assertThat(subscriptionStatus(unchanged)).isEqualTo("active");
            assertThat(Instant.parse(get("/v1/me/subscription", unchanged.accessToken())
                            .body()
                            .get("currentPeriodEnd")
                            .asText()))
                    .isBefore(Instant.now());
        }
    }

    @Test
    void withoutAnApiKeyNothingIsAsked() throws Exception {
        Session owner = newUser("방장");
        setPeriodEndAgo(subscribe(owner), "10 minutes");
        revenueCat.enabled = false;

        assertThat(reconciler.reconcile(Instant.now())).isZero();

        assertThat(revenueCat.asked).doesNotContain(owner.userId());
    }

    @Test
    void theCustomerResponseOfRevenueCatIsReadByProduct() throws Exception {
        JsonNode body = objectMapper.readTree("""
                {
                  "request_date": "2026-12-25T00:00:00Z",
                  "subscriber": {
                    "original_app_user_id": "dummy-user",
                    "subscriptions": {
                      "monthly": {
                        "expires_date": "2027-01-24T10:15:30Z",
                        "purchase_date": "2026-12-24T10:15:30Z",
                        "store": "app_store",
                        "unsubscribe_detected_at": null
                      },
                      "play_monthly": {
                        "expires_date": "2027-02-01T00:00:00Z",
                        "store": "play_store"
                      },
                      "lifetime": { "expires_date": null, "store": "app_store" }
                    }
                  }
                }
                """);

        assertThat(RemoteRevenueCatClient.parse(body, "monthly"))
                .contains(new StoreSubscription("app_store", Instant.parse("2027-01-24T10:15:30Z")));
        // Google Play product ids can carry the base plan after a colon.
        assertThat(RemoteRevenueCatClient.parse(body, "play_monthly:base"))
                .contains(new StoreSubscription("play_store", Instant.parse("2027-02-01T00:00:00Z")));
        assertThat(RemoteRevenueCatClient.parse(body, "lifetime")).isEqualTo(Optional.empty());
        assertThat(RemoteRevenueCatClient.parse(body, "something_else")).isEqualTo(Optional.empty());
        assertThat(RemoteRevenueCatClient.parse(objectMapper.readTree("{}"), "monthly")).isEqualTo(Optional.empty());
    }

    private Instant periodEnd(String storeRef) {
        return jdbc.sql("SELECT current_period_end FROM subscriptions WHERE store_ref = :ref")
                .param("ref", storeRef)
                .query((rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class).toInstant())
                .single();
    }
}
