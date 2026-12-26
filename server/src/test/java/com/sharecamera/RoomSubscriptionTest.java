package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

/**
 * A room's subscription (CLAUDE.md "구독 시작", "구독 갱신", "구독 종료"): it belongs to the room,
 * its creator pays, and it lasts until the paid period (plus 1 hour) is over. Grace after it
 * ended: 30 days. Member cap: 30.
 */
class RoomSubscriptionTest extends IntegrationTest {

    @Test
    void startingUnlocksThisRoomsPhotosOnlyAndLiftsTheLimit() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String otherRoom = createRoom(owner, "다른 방");
        String locked = lockedPhoto(owner, roomId);
        String lockedElsewhere = lockedPhoto(owner, otherRoom);

        subscribe(roomId);

        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(roomPlan(otherRoom)).isEqualTo("free");
        assertThat(photoLocked(locked)).isFalse();
        assertThat(photoRow(locked).get("lock_expires_at")).isNull();
        assertThat(photoLocked(lockedElsewhere)).isTrue();
        String gatheringId = startGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isFalse();
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoLimit").isNull())
                .isTrue();

        JsonNode room = room(owner, roomId);
        assertThat(room.get("plan").asText()).isEqualTo("subscription");
        assertThat(room.get("maxMembers").asInt()).isEqualTo(30);
        assertThat(room.get("prepaid").isNull()).isTrue();
        assertThat(room.get("subscription").get("paidByMe").asBoolean()).isTrue();
        assertThat(room.get("subscription").get("cancelRequestedAt").isNull()).isTrue();
        assertThat(room.get("createdByMe").asBoolean()).isTrue();
        assertThat(room.get("canActivatePrepaid").asBoolean()).isFalse();
        assertThat(room.get("canStartSubscription").asBoolean()).isFalse();
        assertThat(room.get("photoDeletion").isNull()).isTrue();
        assertThat(room.get("coverageEndedAt").isNull()).isTrue();
    }

    @Test
    void aSubscribedRoomCannotBePaidForAgain() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        subscribe(roomId);
        Instant now = Instant.now();

        assertRefused(() -> subscribe(roomId), ErrorCode.ALREADY_SUBSCRIBED);
        assertRefused(() -> prepay(roomId, "small", seoulDay(3)), ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
        assertRefused(
                () -> planService.startSubscription(
                        UUID.fromString(friend.userId()), UUID.fromString(roomId), now.plusSeconds(60), now),
                ErrorCode.FORBIDDEN);
        assertThat(rows(roomId)).isEqualTo(1);
        // The database itself holds one subscription in force per room.
        assertThatThrownBy(() -> jdbc.sql("""
                                INSERT INTO subscriptions (id, room_id, payer_id, status, current_period_end,
                                                           created_at, updated_at)
                                VALUES (:id, :roomId, :payer, 'active', now(), now(), now())
                                """)
                        .param("id", UuidV7.generate())
                        .param("roomId", UUID.fromString(roomId))
                        .param("payer", UUID.fromString(friend.userId()))
                        .update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void onlyTheCreatorOfAFreeRoomIsOfferedAPlan() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);

        assertThat(room(owner, roomId).get("canStartSubscription").asBoolean()).isTrue();
        assertThat(room(owner, roomId).get("canActivatePrepaid").asBoolean()).isTrue();
        assertThat(room(friend, roomId).get("canStartSubscription").asBoolean()).isFalse();
        assertThat(room(friend, roomId).get("createdByMe").asBoolean()).isFalse();
    }

    @Test
    void thePeriodEndIsActedOnByTimeButNotWithinTheSlackForLateRenewals() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        subscribe(roomId);

        setPeriodEndAgo(roomId, "30 minutes");
        planService.expireEndedSubscriptions(Instant.now());
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(coverageEndedAt(roomId)).isNull();

        setPeriodEndAgo(roomId, "61 minutes");
        planService.expireEndedSubscriptions(Instant.now());

        assertThat(subscriptionStatus(roomId)).isEqualTo("expired");
        assertThat(roomPlan(roomId)).isEqualTo("free");
        Instant endedAt = coverageEndedAt(roomId);
        assertThat(endedAt).isNotNull();
        planService.expireEndedSubscriptions(Instant.now().plus(Duration.ofHours(5)));
        assertThat(coverageEndedAt(roomId)).isEqualTo(endedAt);
    }

    @Test
    void afterTheEndNewPhotosAreLimitedAndOldOnesStayUnlocked() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        subscribe(roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String whileSubscribed = uploadPhoto(owner, gatheringId).get("id").asText();

        expireSubscription(roomId);

        JsonNode room = room(friend, roomId);
        assertThat(room.get("plan").asText()).isEqualTo("free");
        assertThat(room.get("maxMembers").asInt()).isEqualTo(6);
        assertThat(room.get("subscription").isNull()).isTrue();
        assertThat(Instant.parse(room.get("retentionUntil").asText()))
                .isEqualTo(Instant.parse(room.get("coverageEndedAt").asText()).plus(Duration.ofDays(30)));
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isTrue();
        assertThat(photoLocked(whileSubscribed)).isFalse();
        assertThat(get("/v1/photos/" + whileSubscribed + "/original-url", friend.accessToken()).status())
                .isEqualTo(200);

        // Subscribing again unlocks what was locked meanwhile and clears the end.
        subscribe(roomId);
        assertThat(coverageEndedAt(roomId)).isNull();
        assertThat(room(owner, roomId).get("lockedPhotos").isNull()).isTrue();
    }

    @Test
    void renewingMovesThePeriodEndForwardOnly() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID id = UUID.fromString(roomId);
        subscribe(roomId);
        Instant later = Instant.now().plus(Duration.ofDays(60)).truncatedTo(ChronoUnit.MILLIS);

        assertThat(planService.renewSubscription(id, later, Instant.now())).isTrue();
        assertThat(planService.renewSubscription(id, later.minus(Duration.ofDays(20)), Instant.now()))
                .isTrue();

        assertThat(Instant.parse(room(owner, roomId).get("subscription").get("currentPeriodEnd").asText()))
                .isEqualTo(later);
        assertThat(rows(roomId)).isEqualTo(1);
        expireSubscription(roomId);
        assertThat(planService.renewSubscription(id, later, Instant.now())).isFalse();
        assertThat(roomPlan(roomId)).isEqualTo("free");
    }

    @Test
    void onlyThePayerCancelsAndItRunsUntilThePeriodEnds() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String cancel = "/v1/rooms/" + roomId + "/subscription/cancel";
        assertError(post(cancel, owner.accessToken(), null), 404, "NOT_FOUND");
        subscribe(roomId);

        assertError(post(cancel, friend.accessToken(), null), 403, "FORBIDDEN");
        assertError(post(cancel, outsider.accessToken(), null), 403, "FORBIDDEN");
        assertError(post(cancel, null, null), 401, "UNAUTHORIZED");
        Response cancelled = post(cancel, owner.accessToken(), null);

        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.body().get("roomId").asText()).isEqualTo(roomId);
        assertThat(cancelled.body().get("cancelRequestedAt").isNull()).isFalse();
        assertThat(post(cancel, owner.accessToken(), null).body().get("cancelRequestedAt"))
                .isEqualTo(cancelled.body().get("cancelRequestedAt"));
        planService.expireEndedSubscriptions(Instant.now());
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(room(friend, roomId).get("subscription").get("paidByMe").asBoolean()).isFalse();
        expireSubscription(roomId);
        assertThat(roomPlan(roomId)).isEqualTo("free");
    }

    @Test
    void thePayerWhoLeftKeepsPayingAndCanStillFindAndCancelIt() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        subscribe(roomId);

        assertThat(post("/v1/rooms/" + roomId + "/leave", owner.accessToken(), null).status())
                .isEqualTo(204);

        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(coverageEndedAt(roomId)).isNull();
        JsonNode mine = get("/v1/me/subscriptions", owner.accessToken()).body().get("subscriptions");
        assertThat(mine).hasSize(1);
        assertThat(mine.get(0).get("roomName").asText()).isEqualTo("우리 방");
        assertThat(get("/v1/me/subscriptions", friend.accessToken()).body().get("subscriptions")).isEmpty();
        assertThat(post("/v1/rooms/" + roomId + "/subscription/cancel", owner.accessToken(), null).status())
                .isEqualTo(200);
    }

    @Test
    void thePayerCancelsBeforeWithdrawing() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        subscribe(roomId);

        assertError(delete("/v1/me", owner.accessToken(), null), 409, "SUBSCRIPTION_ACTIVE");
        // Nothing of the withdrawal happened.
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(get("/v1/me", owner.accessToken()).status()).isEqualTo(200);

        post("/v1/rooms/" + roomId + "/subscription/cancel", owner.accessToken(), null);
        assertThat(delete("/v1/me", owner.accessToken(), null).status()).isEqualTo(204);

        // The paid period still belongs to the room.
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertRefused(() -> subscribe(roomId), ErrorCode.UNAUTHORIZED);
    }

    @Test
    void thePricesAndNumbersOfThePlansArePublic() throws Exception {
        Response response = get("/v1/plans", null);
        assertThat(response.status()).isEqualTo(200);
        JsonNode plans = response.body();

        assertThat(plans.get("currency").asText()).isEqualTo("KRW");
        assertThat(plans.get("vatIncluded").asBoolean()).isTrue();
        assertThat(plans.get("prepaid").get("tiers"))
                .extracting(tier -> tier.get("price").asInt())
                .containsExactly(4900, 9900, 19900);
        assertThat(plans.get("subscription").get("monthlyPrice").asInt()).isEqualTo(2900);
        assertThat(plans.get("subscription").get("refundDays").asInt()).isEqualTo(7);
        assertThat(plans.get("free").get("gatheringStartsPerDay").asInt()).isEqualTo(1);
        assertThat(plans.get("free").get("limitWarningAt").asInt()).isEqualTo(80);
        assertThat(plans.get("free").get("maxMembers").asInt()).isEqualTo(6);
        assertThat(plans.get("free").get("photosPerGathering").asInt()).isEqualTo(100);
        assertThat(plans.get("subscription").get("maxMembers").asInt()).isEqualTo(30);
        assertThat(plans.get("subscription").get("graceDays").asInt()).isEqualTo(30);
        assertThat(plans.get("prepaid").get("tiers"))
                .extracting(tier -> tier.get("maxMembers").asInt())
                .containsExactly(50, 150, 300);
        assertThat(plans.get("prepaid").get("maxPhotos").asInt()).isEqualTo(10000);
        assertThat(plans.get("prepaid").get("maxPhotosPerUploader").asInt()).isEqualTo(300);
        assertThat(plans.get("prepaid").get("keepDays").asInt()).isEqualTo(90);
    }

    private JsonNode room(Session user, String roomId) throws Exception {
        return get("/v1/rooms/" + roomId, user.accessToken()).body();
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

    private int rows(String roomId) {
        return jdbc.sql("SELECT count(*) FROM subscriptions WHERE room_id = :roomId")
                .param("roomId", UUID.fromString(roomId))
                .query(Integer.class)
                .single();
    }

    private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
