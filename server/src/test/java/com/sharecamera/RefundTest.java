package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.payment.Payment;
import com.sharecamera.payment.PaymentService.Purchase;
import com.sharecamera.payment.PaymentService.VerifiedPayment;
import com.sharecamera.photo.DailyPhotoJobs;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "환불": full, only before use; the room is free at once and no photo is changed. The room's
 * first refund also holds the free retention back for a few days.
 */
class RefundTest extends IntegrationTest {

    @Autowired
    private DailyPhotoJobs dailyJobs;

    @Autowired
    private TransactionTemplate tx;

    // ---- prepaid

    @Test
    void refundingAnUnusedPrepaidRoomMakesItFreeAgain() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String code = createInvite(owner, roomId);
        UUID payment = prepay(roomId, "small", seoulDay(30));
        String event = eventGathering(roomId);

        Payment refunded = paymentService.refund(payment, Db.now());

        assertThat(refunded.status()).isEqualTo("refunded");
        assertThat(refunded.refundedAt()).isNotNull();
        assertThat(refunded.refundable()).isFalse();
        assertThat(refunded.refundReason()).isEqualTo("ALREADY_REFUNDED");
        JsonNode room = get("/v1/rooms/" + roomId, owner.accessToken()).body();
        assertThat(room.get("plan").asText()).isEqualTo("free");
        assertThat(room.get("maxMembers").asInt()).isEqualTo(6);
        assertThat(room.get("prepaid").isNull()).isTrue();
        assertThat(room.get("payment").isNull()).isTrue();
        assertThat(room.get("openGatheringId").isNull()).isTrue();
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM rooms WHERE id = :id AND prepaid_tier IS NULL AND event_date IS NULL
                           AND upload_from IS NULL AND upload_until IS NULL AND keep_until IS NULL
                        """)
                .param("id", UUID.fromString(roomId))
                .query(Integer.class)
                .single()).isEqualTo(1);
        assertThat(get("/v1/gatherings/" + event, owner.accessToken()).body().get("status").asText())
                .isEqualTo("closed");
        // The link lasts a free room's time again, counted from when it was made.
        assertThat(jdbc.sql("SELECT expires_at = created_at + interval '7 days' FROM invites WHERE code = :code")
                .param("code", code)
                .query(Boolean.class)
                .single()).isTrue();

        // It can be bought again, with its own event gathering.
        assertThat(coverageEndedAt(roomId)).isNull();

        prepay(roomId, "large", seoulDay(3));
        assertThat(eventGathering(roomId)).isNotEqualTo(event);
    }

    @Test
    void aPhotoInTheEventEndsTheRightToARefundEvenWhenTakenOut() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "small", seoulDay(0));
        // Started and never finished: no use.
        startUpload(owner, eventGathering(roomId), newHash(), "camera");
        assertThat(payerView(owner, roomId).get("refundable").asBoolean()).isTrue();

        String photo = uploadPhoto(owner, eventGathering(roomId)).get("id").asText();
        assertRefused(payment);
        assertThat(delete("/v1/photos/" + photo, owner.accessToken(), null).status()).isEqualTo(204);

        assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("PHOTO_UPLOADED");
        assertRefused(payment);
        assertThat(roomPlan(roomId)).isEqualTo("prepaid");
    }

    @Test
    void photosFromBeforeThePrepaymentDoNotCountAsUse() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        uploadPhoto(owner, startGathering(owner, roomId));
        UUID payment = prepay(roomId, "small", seoulDay(3));

        assertThat(paymentService.refund(payment, Db.now()).status()).isEqualTo("refunded");
    }

    @Test
    void aLateUploadToTheEarlierGatheringIsUseOfThePrepayment() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String earlier = startGathering(owner, roomId);
        uploadPhoto(owner, earlier);
        UUID payment = prepay(roomId, "small", seoulDay(3));

        // The gathering the purchase closed still takes photos for a day, unlocked.
        uploadPhoto(owner, earlier);

        assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("PHOTO_UPLOADED");
        assertRefused(payment);
    }

    // ---- subscription

    @Test
    void anUnusedSubscriptionIsRefundedWithinSevenDaysAndEndsAtOnce() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        uploadPhoto(owner, startGathering(owner, roomId));
        UUID payment = subscribe(roomId);
        Instant late = Db.now().plus(Duration.ofDays(7)).plusSeconds(1);

        assertThatThrownBy(() -> paymentService.refund(payment, late)).isInstanceOf(ApiException.class);
        paymentService.refund(payment, Db.now().plus(Duration.ofDays(7)).minusSeconds(60));

        assertThat(roomPlan(roomId)).isEqualTo("free");
        assertThat(subscriptionStatus(roomId)).isEqualTo("expired");
        // Nothing was ever paid for, so no grace starts.
        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void aPhotoSinceThePaymentLeavesOnlyCancelling() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        UUID payment = subscribe(roomId);
        String photo = uploadPhoto(friend, startGathering(owner, roomId)).get("id").asText();
        delete("/v1/photos/" + photo, friend.accessToken(), null);

        assertRefused(payment);
        assertThat(post("/v1/rooms/" + roomId + "/subscription/cancel", owner.accessToken(), null).status())
                .isEqualTo(200);
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
    }

    @Test
    void onlyTheLatestPeriodOfTheSubscriptionInForceCanBeRefunded() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID first = subscribe(roomId);
        UUID second = renew(roomId);

        assertRefused(first);
        expireSubscription(roomId);
        assertRefused(second);
        // A new subscription is not ended through a payment of the old one.
        UUID third = subscribe(roomId);
        assertRefused(second);
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        paymentService.refund(third, Db.now());
        assertThat(roomPlan(roomId)).isEqualTo("free");
    }

    // ---- starting a gathering or gaining a member is use

    @Test
    void aGatheringStartedSinceThePaymentIsUseOfASubscription() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID payment = subscribe(roomId);

        endGathering(owner, startGathering(owner, roomId));

        assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("GATHERING_STARTED");
        assertThatThrownBy(() -> paymentService.refund(payment, Db.now()))
                .hasMessage("모임을 시작한 뒤에는 환불할 수 없어요.");
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
    }

    @Test
    void someoneJoiningSinceThePaymentIsUseEvenAfterTheyLeft() throws Exception {
        for (boolean prepaid : new boolean[] {true, false}) {
            Session owner = newUser("방장");
            Session friend = newUser("친구");
            String roomId = createRoom(owner, "우리 방");
            UUID payment = prepaid ? prepay(roomId, "small", seoulDay(3)) : subscribe(roomId);

            join(friend, roomId, owner);
            assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("MEMBER_JOINED");
            assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status())
                    .isEqualTo(204);

            assertThatThrownBy(() -> paymentService.refund(payment, Db.now()))
                    .hasMessage("다른 사람이 방에 들어온 뒤에는 환불할 수 없어요.");
            assertThat(roomPlan(roomId)).isEqualTo(prepaid ? "prepaid" : "subscription");
        }
    }

    @Test
    void aFormerMemberComingBackAfterThePaymentIsUse() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        assertThat(post("/v1/rooms/" + roomId + "/members/" + friend.userId() + "/kick", owner.accessToken(), null)
                        .status())
                .isLessThan(300);
        UUID payment = subscribe(roomId);
        assertThat(payerView(owner, roomId).get("refundable").asBoolean()).isTrue();
        assertThat(delete("/v1/rooms/" + roomId + "/members/" + friend.userId() + "/kick", owner.accessToken(), null)
                        .status())
                .isLessThan(300);
        // Lifting the kick alone brings nobody in.
        assertThat(payerView(owner, roomId).get("refundable").asBoolean()).isTrue();

        join(friend, roomId, owner);

        assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("MEMBER_JOINED");
        assertRefused(payment);
    }

    @Test
    void membersFromBeforeThePaymentAreNotUse() throws Exception {
        Session owner = newUser("방장");
        Session stays = newUser("친구");
        Session leaves = newUser("동생");
        String roomId = createRoom(owner, "우리 방");
        join(stays, roomId, owner);
        join(leaves, roomId, owner);
        UUID payment = subscribe(roomId);

        // Opening the link again as a member changes nothing, and neither does leaving.
        join(stays, roomId, owner);
        post("/v1/rooms/" + roomId + "/leave", leaves.accessToken(), null);

        assertThat(paymentService.refund(payment, Db.now()).status()).isEqualTo("refunded");
    }

    // ---- the grace after a refund: the room's first one only

    @Test
    void theFirstRefundOfARoomKeepsOldPhotosForSevenDays() throws Exception {
        for (boolean prepaid : new boolean[] {true, false}) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            String photo = oldFreePhoto(owner, roomId);
            UUID payment = prepaid ? prepay(roomId, "small", seoulDay(3)) : subscribe(roomId);
            assertThat(refundGraceUntil(roomId)).isNull();
            Instant now = Db.now();

            paymentService.refund(payment, now);

            assertThat(refundGraceUntil(roomId)).isEqualTo(now.plus(Duration.ofDays(7)));
            // Not the end of a subscription: the screen is told of none.
            assertThat(coverageEndedAt(roomId)).isNull();
            dailyJobs.run();
            assertThat(photoStatus(photo)).isEqualTo("ready");
            setRefundGraceUntil(roomId, "now() + interval '1 minute'");
            dailyJobs.run();
            assertThat(photoStatus(photo)).isEqualTo("ready");

            setRefundGraceUntil(roomId, "now() - interval '1 minute'");
            dailyJobs.run();

            assertThat(photoStatus(photo)).isEqualTo("removed");
        }
    }

    @Test
    void aLaterRefundOfTheSameRoomGivesNoNewGrace() throws Exception {
        for (boolean prepaidFirst : new boolean[] {true, false}) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            String photo = oldFreePhoto(owner, roomId);
            paymentService.refund(
                    prepaidFirst ? prepay(roomId, "small", seoulDay(3)) : subscribe(roomId), Db.now());
            setRefundGraceUntil(roomId, "now() - interval '1 day'");
            Instant first = refundGraceUntil(roomId);

            // Buying again does not clear the mark, and the other kind of plan shares it.
            UUID again = prepaidFirst ? subscribe(roomId) : prepay(roomId, "small", seoulDay(3));
            assertThat(refundGraceUntil(roomId)).isEqualTo(first);
            paymentService.refund(again, Db.now());

            assertThat(refundGraceUntil(roomId)).isEqualTo(first);
            dailyJobs.run();
            assertThat(photoStatus(photo)).isEqualTo("removed");
        }
    }

    @Test
    void aRefundedRenewalStillGetsTheSubscriptionGrace() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        subscribe(roomId);
        String gathering = startGathering(owner, roomId);
        String photo = uploadPhoto(owner, gathering).get("id").asText();
        endGathering(owner, gathering);
        setEndedAgo(gathering, "40 days");
        paymentService.refund(renew(roomId), Db.now());

        // The short grace of the refund is over; the grace of the ended subscription is not.
        setRefundGraceUntil(roomId, "now() - interval '1 day'");
        setCoverageEndedAgo(roomId, "29 days");
        dailyJobs.run();
        assertThat(photoStatus(photo)).isEqualTo("ready");

        setCoverageEndedAgo(roomId, "31 days");
        dailyJobs.run();
        assertThat(photoStatus(photo)).isEqualTo("removed");
    }

    @Test
    void theDeletionBannerIsNeverEarlierThanTheGraceOfARefund() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        oldFreePhoto(owner, roomId);
        paymentService.refund(prepay(roomId, "small", seoulDay(3)), Db.now());

        JsonNode deletion = get("/v1/rooms/" + roomId, owner.accessToken()).body().get("photoDeletion");

        assertThat(Instant.parse(deletion.get("at").asText())).isEqualTo(refundGraceUntil(roomId));
        assertThat(deletion.get("photoCount").asInt()).isEqualTo(1);

        // A gathering due later than the grace keeps its own date.
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '1 day' WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        deletion = get("/v1/rooms/" + roomId, owner.accessToken()).body().get("photoDeletion");
        assertThat(Instant.parse(deletion.get("at").asText())).isAfter(refundGraceUntil(roomId));
    }

    @Test
    void theGraceOfARefundDoesNotKeepLockedPhotos() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        paymentService.refund(subscribe(roomId), Db.now());
        String gathering = startGathering(owner, roomId);
        seedReadyPhotos(gathering, owner, 100);
        String photo = uploadPhoto(owner, gathering).get("id").asText();
        assertThat(photoLocked(photo)).isTrue();
        jdbc.sql("UPDATE photos SET lock_expires_at = now() - interval '1 minute' WHERE id = :id")
                .param("id", UUID.fromString(photo))
                .update();

        dailyJobs.run();

        assertThat(photoStatus(photo)).isEqualTo("removed");
    }

    // ---- a payment that opened locked photos is used

    @Test
    void aPaymentThatOpenedALockedPhotoCannotBeRefunded() throws Exception {
        for (boolean prepaid : new boolean[] {true, false}) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            String gathering = startGathering(owner, roomId);
            seedReadyPhotos(gathering, owner, 100);
            String photo = uploadPhoto(owner, gathering).get("id").asText();
            assertThat(photoLocked(photo)).isTrue();
            endGathering(owner, gathering);

            UUID payment = prepaid ? prepay(roomId, "small", seoulDay(3)) : subscribe(roomId);

            assertThat(photoLocked(photo)).isFalse();
            assertThat(unlockedBy(payment)).isEqualTo(1);
            assertThat(payerView(owner, roomId).get("refundable").asBoolean()).isFalse();
            assertThat(payerView(owner, roomId).get("refundReason").asText()).isEqualTo("PHOTOS_UNLOCKED");
            assertRefused(payment);
            // Taking the photo out afterwards does not give the right back.
            assertThat(delete("/v1/photos/" + photo, owner.accessToken(), null).status()).isEqualTo(204);
            assertRefused(payment);
            assertThat(roomPlan(roomId)).isEqualTo(prepaid ? "prepaid" : "subscription");
        }
    }

    @Test
    void withNothingLockedThePaymentIsRefundedAndNoPhotoChanges() throws Exception {
        for (boolean prepaid : new boolean[] {true, false}) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            String exactly = startGathering(owner, roomId);
            seedReadyPhotos(exactly, owner, 100);
            endGathering(owner, exactly);
            // Over the limit and open already, as photos of an earlier paid time are.
            String over = startLimitedGathering(owner, roomId);
            seedReadyPhotos(over, owner, 130);
            UUID payment = prepaid ? prepay(roomId, "small", seoulDay(3)) : subscribe(roomId);
            List<Map<String, Object>> before = photoStates(roomId);

            assertThat(unlockedBy(payment)).isZero();
            paymentService.refund(payment, Db.now());

            assertThat(roomPlan(roomId)).isEqualTo("free");
            assertThat(photoStates(roomId)).isEqualTo(before);
        }
    }

    @Test
    void refundingTheLatestRenewalLeavesThePhotosOfEarlierPeriodsAlone() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        subscribe(roomId);
        String gathering = startGathering(owner, roomId);
        seedReadyPhotos(gathering, owner, 130);
        uploadPhoto(owner, gathering);
        endGathering(owner, gathering);
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '40 days' WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        UUID renewal = renew(roomId);
        List<Map<String, Object>> before = photoStates(roomId);

        assertThat(unlockedBy(renewal)).isZero();
        paymentService.refund(renewal, Db.now());
        dailyJobs.run();

        assertThat(roomPlan(roomId)).isEqualTo("free");
        assertThat(coverageEndedAt(roomId)).isNotNull();
        assertThat(before).hasSize(131).allSatisfy(photo -> {
            assertThat(photo.get("status")).isEqualTo("ready");
            assertThat(photo.get("locked")).isEqualTo(false);
            assertThat(photo.get("lock_expires_at")).isNull();
        });
        assertThat(photoStates(roomId)).isEqualTo(before);
    }

    // ---- who and how often

    @Test
    void aSecondRefundChangesNothing() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID payment = subscribe(roomId);
        Payment first = paymentService.refund(payment, Db.now());
        UUID next = subscribe(roomId);

        Payment second = paymentService.refund(payment, Db.now());

        assertThat(second.refundedAt()).isEqualTo(first.refundedAt());
        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(next).isNotEqualTo(payment);
    }

    @Test
    void theDevRefundDoesNotExistWithoutTheLocalProfile() throws Exception {
        Session owner = newUser("방장");
        UUID payment = subscribe(createRoom(owner, "우리 방"));

        assertThat(post("/v1/dev/payments/" + payment + "/refund", owner.accessToken(), null).status())
                .isEqualTo(404);
    }

    @Test
    void twoRefundsAtOnceRefundOnce() throws Exception {
        for (int round = 0; round < 3; round++) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            UUID payment = prepay(roomId, "small", seoulDay(3));
            Callable<String> refund = () -> paymentService.refund(payment, Db.now()).status();

            assertThat(together(List.of(refund, refund, refund))).containsOnly("refunded");
            assertThat(roomPlan(roomId)).isEqualTo("free");
        }
    }

    // ---- races

    @Test
    void anUploadThatFinishesFirstStopsTheRefundAndOtherwiseFollowsFreeRules() throws Exception {
        for (int round = 0; round < 6; round++) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "결혼식");
            UUID payment = prepay(roomId, "small", seoulDay(0));
            String event = eventGathering(roomId);
            String photo = uploadFilesOnly(owner, event);

            List<String> outcomes = together(List.of(
                    () -> "upload " + post("/v1/photos/" + photo + "/complete", owner.accessToken(), null).status(),
                    () -> {
                        try {
                            return "refund " + paymentService.refund(payment, Db.now()).status();
                        } catch (ApiException e) {
                            return "refund " + e.code();
                        }
                    }));

            assertThat(outcomes.get(0)).isEqualTo("upload 200");
            if (outcomes.get(1).equals("refund refunded")) {
                assertThat(roomPlan(roomId)).isEqualTo("free");
                // Judged after the refund, so under the free rules.
                assertThat(lockedCount(event)).isZero();
            } else {
                assertThat(outcomes.get(1)).isEqualTo("refund REFUND_NOT_ALLOWED");
                assertThat(roomPlan(roomId)).isEqualTo("prepaid");
            }
            assertThat(photoStatus(photo)).isEqualTo("ready");
        }
    }

    @Test
    void anUploadAfterARefundIsLimitedLikeAnyFreeOne() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        String pending = uploadFilesOnly(owner, event);
        paymentService.refund(payment, Db.now());
        seedReadyPhotos(event, owner, 100);

        Response completed = post("/v1/photos/" + pending + "/complete", owner.accessToken(), null);

        assertThat(completed.status()).isEqualTo(200);
        assertThat(completed.body().get("locked").asBoolean()).isTrue();
    }

    @Test
    void anUploadWaitingBehindAPaymentCountsAsUseOfIt() throws Exception {
        Session owner = newUser("방장");
        // Not the payer: the payment locks the payer's row, which an upload of theirs holds.
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gathering = startGathering(owner, roomId);
        String photo = uploadFilesOnly(friend, gathering);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        record Waiting(Future<Integer> upload, UUID payment) {}

        Waiting waiting = tx.execute(status -> {
            jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                    .param("id", UUID.fromString(roomId))
                    .query()
                    .listOfRows();
            Future<Integer> upload = pool.submit(
                    () -> post("/v1/photos/" + photo + "/complete", friend.accessToken(), null).status());
            pause();
            // Paid while the completion waits for the room.
            return new Waiting(upload, subscribe(roomId));
        });

        assertThat(waiting.upload().get(10, TimeUnit.SECONDS)).isEqualTo(200);
        pool.shutdown();
        assertRefused(waiting.payment());
    }

    @Test
    void aPhotoLockedJustBeforeThePaymentIsCountedAsOpenedByIt() throws Exception {
        Session owner = newUser("방장");
        // Not the payer: the payment locks the payer's row, which an upload of theirs holds.
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gathering = startGathering(owner, roomId);
        seedReadyPhotos(gathering, owner, 100);
        String photo = uploadFilesOnly(friend, gathering);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        record Waiting(Future<Integer> upload, Future<UUID> payment) {}

        // The completion queues for the room first, the payment behind it.
        Waiting waiting = tx.execute(status -> {
            jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                    .param("id", UUID.fromString(roomId))
                    .query()
                    .listOfRows();
            Future<Integer> upload = pool.submit(
                    () -> post("/v1/photos/" + photo + "/complete", friend.accessToken(), null).status());
            pause();
            Future<UUID> payment = pool.submit(() -> subscribe(roomId));
            pause();
            return new Waiting(upload, payment);
        });

        assertThat(waiting.upload().get(10, TimeUnit.SECONDS)).isEqualTo(200);
        UUID payment = waiting.payment().get(10, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(photoLocked(photo)).isFalse();
        assertThat(unlockedBy(payment)).isEqualTo(1);
        assertRefused(payment);
    }

    @Test
    void aRefundAndARenewalDoNotBothWin() throws Exception {
        for (int round = 0; round < 6; round++) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "우리 방");
            UUID payment = subscribe(roomId);

            List<String> outcomes = together(List.of(
                    () -> {
                        try {
                            return paymentService.refund(payment, Db.now()).status();
                        } catch (ApiException e) {
                            return e.code().name();
                        }
                    },
                    () -> {
                        try {
                            renew(roomId);
                            return "renewed";
                        } catch (ApiException e) {
                            return e.code().name();
                        }
                    }));

            if (outcomes.get(0).equals("refunded")) {
                assertThat(outcomes.get(1)).isEqualTo("PLAN_CHANGE_NOT_ALLOWED");
                assertThat(roomPlan(roomId)).isEqualTo("free");
            } else {
                assertThat(outcomes).containsExactly("REFUND_NOT_ALLOWED", "renewed");
                assertThat(roomPlan(roomId)).isEqualTo("subscription");
            }
        }
    }

    // ----

    /** A photo of a free room's gathering that the free retention is already due to remove. */
    private String oldFreePhoto(Session owner, String roomId) throws Exception {
        String gathering = startGathering(owner, roomId);
        String photo = uploadPhoto(owner, gathering).get("id").asText();
        endGathering(owner, gathering);
        setEndedAgo(gathering, "31 days");
        return photo;
    }

    /** The interval is a test constant. */
    private void setEndedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private Instant refundGraceUntil(String roomId) {
        return jdbc.sql("SELECT refund_grace_until FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getObject(1, java.time.OffsetDateTime.class)))
                .single()
                .map(java.time.OffsetDateTime::toInstant)
                .orElse(null);
    }

    /** The value is a test constant. */
    private void setRefundGraceUntil(String roomId, String value) {
        jdbc.sql("UPDATE rooms SET refund_grace_until = " + value + " WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }

    private UUID renew(String roomId) {
        Instant now = Db.now();
        return paymentService.apply(
                new VerifiedPayment(
                        Purchase.SUBSCRIPTION_RENEWAL,
                        creatorOf(roomId),
                        UUID.fromString(roomId),
                        null,
                        null,
                        now.plus(Duration.ofDays(60)),
                        2900,
                        "test-" + UUID.randomUUID(),
                        now),
                now);
    }

    private <T> List<T> together(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = calls.stream()
                .map(call -> pool.submit(() -> {
                    go.await();
                    return call.call();
                }))
                .toList();
        go.countDown();
        List<T> results = new java.util.ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return results;
    }

    private static void pause() {
        try {
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void assertRefused(UUID payment) {
        assertThatThrownBy(() -> paymentService.refund(payment, Db.now()))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.REFUND_NOT_ALLOWED));
    }

    private JsonNode payerView(Session payer, String roomId) throws Exception {
        return get("/v1/rooms/" + roomId, payer.accessToken()).body().get("payment");
    }

    private int unlockedBy(UUID payment) {
        return jdbc.sql("SELECT unlocked_photo_count FROM payments WHERE id = :id")
                .param("id", payment)
                .query(Integer.class)
                .single();
    }

    private List<Map<String, Object>> photoStates(String roomId) {
        return jdbc.sql("SELECT id, status, locked, lock_expires_at FROM photos WHERE room_id = :id ORDER BY id")
                .param("id", UUID.fromString(roomId))
                .query()
                .listOfRows();
    }

    private List<UUID> locked(String gatheringId) {
        return jdbc.sql("SELECT id FROM photos WHERE gathering_id = :id AND locked")
                .param("id", UUID.fromString(gatheringId))
                .query(UUID.class)
                .list();
    }

    private int lockedCount(String gatheringId) {
        return locked(gatheringId).size();
    }
}
