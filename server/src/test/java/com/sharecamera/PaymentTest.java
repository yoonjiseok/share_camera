package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.payment.PaymentService.Purchase;
import com.sharecamera.payment.PaymentService.VerifiedPayment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Recording payments and showing them to their payer. Prices: 4,900 / 9,900 / 19,900 prepaid,
 * 2,900 a month.
 */
class PaymentTest extends IntegrationTest {

    @Test
    void aPaymentIsRecordedWithWhatItBought() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "행사");

        UUID id = prepay(roomId, "medium", seoulDay(3));

        Map<String, Object> row = row(id);
        assertThat(row.get("kind")).isEqualTo("prepaid");
        assertThat(row.get("prepaid_tier")).isEqualTo("medium");
        assertThat(row.get("amount")).isEqualTo(9900);
        assertThat(row.get("status")).isEqualTo("paid");
        assertThat(row.get("payer_id")).isEqualTo(UUID.fromString(owner.userId()));
        assertThat(row.get("subscription_id")).isNull();
        assertThat(row.get("paid_at")).isNotNull();
        assertThat(row.get("refunded_at")).isNull();
    }

    @Test
    void anAmountThatIsNotThePriceIsRefusedAndNothingChanges() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "행사");

        for (int amount : new int[] {0, 100, 4899, 4901, 9900}) {
            assertRefused(Purchase.PREPAID, owner, roomId, "small", amount, ErrorCode.PAYMENT_AMOUNT_MISMATCH);
        }
        assertRefused(Purchase.SUBSCRIPTION_START, owner, roomId, null, 2800, ErrorCode.PAYMENT_AMOUNT_MISMATCH);
        assertRefused(Purchase.PREPAID, owner, roomId, "huge", 4900, ErrorCode.VALIDATION);
        assertRefused(Purchase.PREPAID, owner, roomId, null, 4900, ErrorCode.VALIDATION);

        assertThat(roomPlan(roomId)).isEqualTo("free");
        assertThat(paymentCount(roomId)).isZero();
    }

    @Test
    void theSameProviderPaymentIsAppliedOnce() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Instant now = Db.now();
        VerifiedPayment payment = payment(Purchase.SUBSCRIPTION_START, owner, roomId, null, 2900, "p-" + roomId, now);

        UUID first = paymentService.apply(payment, now);
        UUID again = paymentService.apply(payment, now);

        assertThat(again).isEqualTo(first);
        assertThat(paymentCount(roomId)).isEqualTo(1);
        // The same number for something else is not taken.
        String other = createRoom(owner, "다른 방");
        assertThatThrownBy(() -> paymentService.apply(
                        payment(Purchase.SUBSCRIPTION_START, owner, other, null, 2900, "p-" + roomId, now), now))
                .isInstanceOf(ApiException.class);
        assertThat(roomPlan(other)).isEqualTo("free");
    }

    @Test
    void aRenewalIsRecordedAndACancelledOrEndedSubscriptionTakesNone() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        assertRefused(Purchase.SUBSCRIPTION_RENEWAL, owner, roomId, null, 2900, ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
        subscribe(roomId);
        Instant now = Db.now();

        paymentService.apply(
                payment(Purchase.SUBSCRIPTION_RENEWAL, owner, roomId, null, 2900, "r-" + roomId, now), now);

        assertThat(paymentCount(roomId)).isEqualTo(2);
        post("/v1/rooms/" + roomId + "/subscription/cancel", owner.accessToken(), null);
        assertRefused(Purchase.SUBSCRIPTION_RENEWAL, owner, roomId, null, 2900, ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
        expireSubscription(roomId);
        assertRefused(Purchase.SUBSCRIPTION_RENEWAL, owner, roomId, null, 2900, ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
        assertThat(paymentCount(roomId)).isEqualTo(2);
    }

    @Test
    void aPrepaidRoomCannotChangeItsTier() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "행사");
        prepay(roomId, "medium", seoulDay(3));

        for (String tier : new String[] {"small", "large"}) {
            assertThatThrownBy(() -> prepay(roomId, tier, seoulDay(3)))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.PLAN_CHANGE_NOT_ALLOWED));
        }
        assertThat(paymentCount(roomId)).isEqualTo(1);
    }

    @Test
    void theHistoryIsThePayersOwnNewestFirstAndPaged() throws Exception {
        Session owner = newUser("방장");
        Session other = newUser("남");
        List<String> mine = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String roomId = createRoom(owner, "방 " + i);
            mine.add(subscribe(roomId).toString());
        }
        prepay(createRoom(other, "남의 방"), "small", seoulDay(1));

        JsonNode first = get("/v1/me/payments?limit=2", owner.accessToken()).body();
        JsonNode second = get("/v1/me/payments?limit=2&cursor=" + first.get("nextCursor").asText(), owner.accessToken())
                .body();

        assertThat(first.get("payments")).extracting(p -> p.get("paymentId").asText())
                .containsExactly(mine.get(2), mine.get(1));
        assertThat(second.get("payments")).extracting(p -> p.get("paymentId").asText())
                .containsExactly(mine.get(0));
        assertThat(second.get("nextCursor").isNull()).isTrue();
        JsonNode payment = first.get("payments").get(0);
        assertThat(payment.get("roomName").asText()).isEqualTo("방 2");
        assertThat(payment.get("kind").asText()).isEqualTo("subscription");
        assertThat(payment.get("tier").isNull()).isTrue();
        assertThat(payment.get("amount").asInt()).isEqualTo(2900);
        assertThat(payment.get("status").asText()).isEqualTo("paid");
        assertThat(payment.get("refundable").asBoolean()).isTrue();
        assertThat(payment.get("refundReason").isNull()).isTrue();
        assertThat(Instant.parse(payment.get("refundDeadline").asText()))
                .isEqualTo(Instant.parse(payment.get("paidAt").asText()).plusSeconds(7 * 86400));
        assertThat(get("/v1/me/payments", other.accessToken()).body().get("payments")).hasSize(1);
        assertError(get("/v1/me/payments", null), 401, "UNAUTHORIZED");
        assertError(get("/v1/me/payments?cursor=nonsense", owner.accessToken()), 400, "VALIDATION");
    }

    @Test
    void onlyThePayerSeesThePaymentOnTheRoom() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("payment").isNull()).isTrue();
        subscribe(roomId);

        JsonNode mine = get("/v1/rooms/" + roomId, owner.accessToken()).body().get("payment");
        JsonNode theirs = get("/v1/rooms/" + roomId, friend.accessToken()).body();

        assertThat(mine.get("amount").asInt()).isEqualTo(2900);
        assertThat(mine.get("refundable").asBoolean()).isTrue();
        assertThat(theirs.get("payment").isNull()).isTrue();
        assertThat(theirs.get("plan").asText()).isEqualTo("subscription");
        assertThat(theirs.toString()).doesNotContain("2900");
    }

    @Test
    void afterWithdrawalOnlyTheUserIdTiesThePaymentToAnyone() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "행사");
        UUID id = prepay(roomId, "small", seoulDay(1));

        assertThat(delete("/v1/me", owner.accessToken(), null).status()).isEqualTo(204);

        Map<String, Object> row = row(id);
        assertThat(row.get("amount")).isEqualTo(4900);
        assertThat(row.get("status")).isEqualTo("paid");
        // Nothing about the person is in this table: a new column has to be looked at here.
        assertThat(row.keySet()).containsExactlyInAnyOrder(
                "id", "room_id", "payer_id", "kind", "prepaid_tier", "subscription_id", "period_end",
                "amount", "provider_payment_id", "status", "paid_at", "refunded_at",
                "unlocked_photo_count");
        Map<String, Object> user = jdbc.sql("SELECT nickname, status FROM users WHERE id = :id")
                .param("id", UUID.fromString(owner.userId()))
                .query()
                .singleRow();
        assertThat(user.get("nickname")).isNull();
        assertThat(user.get("status")).isEqualTo("deleted");
    }

    @Test
    void linkingAnAccountKeepsThePayments() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID id = subscribe(roomId);
        // As a merge does it: everything of one participant moves to the other.
        Session into = newUser("합칠 계정");
        jdbc.sql("DELETE FROM auth_identities WHERE user_id = :id")
                .param("id", UUID.fromString(owner.userId()))
                .update();
        tx.executeWithoutResult(status ->
                merger.merge(UUID.fromString(owner.userId()), UUID.fromString(into.userId()), Db.now()));

        assertThat(row(id).get("payer_id")).isEqualTo(UUID.fromString(into.userId()));
        assertThat(get("/v1/me/payments", into.accessToken()).body().get("payments")).hasSize(1);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.sharecamera.user.AccountMerger merger;

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.transaction.support.TransactionTemplate tx;

    private VerifiedPayment payment(
            Purchase purchase, Session payer, String roomId, String tier, int amount, String providerId, Instant now) {
        boolean prepaid = purchase == Purchase.PREPAID;
        return new VerifiedPayment(
                purchase,
                UUID.fromString(payer.userId()),
                UUID.fromString(roomId),
                tier,
                prepaid ? seoulDay(3) : null,
                prepaid ? null : now.plusSeconds(60 * 86400),
                amount,
                providerId,
                now);
    }

    private void assertRefused(
            Purchase purchase, Session payer, String roomId, String tier, int amount, ErrorCode code) {
        Instant now = Db.now();
        assertThatThrownBy(() -> paymentService.apply(
                        payment(purchase, payer, roomId, tier, amount, "x-" + UUID.randomUUID(), now), now))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    private Map<String, Object> row(UUID id) {
        return jdbc.sql("SELECT * FROM payments WHERE id = :id").param("id", id).query().singleRow();
    }

    private int paymentCount(String roomId) {
        return jdbc.sql("SELECT count(*) FROM payments WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .query(Integer.class)
                .single();
    }
}
