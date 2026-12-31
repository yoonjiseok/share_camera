package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.Db;
import com.sharecamera.payment.PaymentService.Purchase;
import com.sharecamera.payment.PaymentService.VerifiedPayment;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Lookups, reports, payments and refunds, and the numbers. */
@ExtendWith(OutputCaptureExtension.class)
class AdminOperationsTest extends AdminSupport {

    private void renew(String roomId) {
        Instant now = Db.now();
        paymentService.apply(
                new VerifiedPayment(
                        Purchase.SUBSCRIPTION_RENEWAL,
                        creatorOf(roomId),
                        uuid(roomId),
                        null,
                        null,
                        now.plus(Duration.ofDays(60)),
                        2900,
                        "test-" + UUID.randomUUID(),
                        now),
                now);
    }

    private static List<JsonNode> list(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).toList();
    }

    private void report(Session reporter, String photoId, String reason) throws Exception {
        assertThat(post("/v1/reports", reporter.accessToken(), Map.of("photoId", photoId, "reason", reason))
                        .status())
                .isEqualTo(204);
    }

    // ---- reports

    @Test
    void openReportsArePagedNewestFirstAndCanBeResolved() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session guest = newGuest("하객", roomId, owner);
        String photo = upload(owner, startGathering(owner, roomId));
        report(guest, photo, "first");
        report(guest, photo, "second");

        JsonNode page = adminGet("/admin/reports?status=open&limit=1").body();
        JsonNode newest = page.get("reports").get(0);
        assertThat(newest.get("reason").asText()).isEqualTo("second");
        assertThat(newest.get("reporterId").asText()).isEqualTo(guest.userId());
        assertThat(newest.get("photoId").asText()).isEqualTo(photo);
        assertThat(newest.get("targetUserId").asText()).isEqualTo(owner.userId());
        assertThat(newest.get("roomId").asText()).isEqualTo(roomId);
        assertThat(newest.get("photoStatus").asText()).isEqualTo("ready");
        JsonNode next = adminGet("/admin/reports?status=open&limit=1&cursor=" + page.get("nextCursor").asText())
                .body();
        assertThat(next.get("reports").get(0).get("reason").asText()).isEqualTo("first");

        String reportId = newest.get("id").asText();
        assertError(adminPost("/admin/reports/" + reportId + "/resolve", Map.of()), 400, "VALIDATION");
        assertThat(adminPost("/admin/reports/" + reportId + "/resolve", Map.of("note", "dismissed")).status())
                .isEqualTo(200);
        // A second resolve leaves the first note.
        assertThat(adminPost("/admin/reports/" + reportId + "/resolve", Map.of("note", "other")).status())
                .isEqualTo(200);

        Map<String, Object> row = jdbc.sql("SELECT status, resolution_note, resolved_at FROM reports WHERE id = :id")
                .param("id", uuid(reportId))
                .query()
                .singleRow();
        assertThat(row.get("status")).isEqualTo("resolved");
        assertThat(row.get("resolution_note")).isEqualTo("dismissed");
        assertThat(row.get("resolved_at")).isNotNull();
        assertThat(audit(reportId)).hasSize(2);
        assertThat(list(adminGet("/admin/reports?status=open").body().get("reports")))
                .extracting(report -> report.get("id").asText())
                .doesNotContain(reportId);
        assertThat(list(adminGet("/admin/reports?status=resolved").body().get("reports")))
                .extracting(report -> report.get("id").asText())
                .contains(reportId);
        assertUntouched(photo);
        assertError(adminGet("/admin/reports?status=nonsense"), 400, "VALIDATION");
        assertError(
                adminPost("/admin/reports/" + UUID.randomUUID() + "/resolve", Map.of("note", "x")), 404, "NOT_FOUND");
    }

    // ---- refunds

    private JsonNode refundBody(UUID payment, boolean force, int expectedStatus) throws Exception {
        Response response = adminPost(
                "/admin/payments/" + payment + "/refund", Map.of("force", force, "reason", "test reason"));
        assertThat(response.status()).isEqualTo(expectedStatus);
        return response.body();
    }

    @Test
    void anUnusedPaymentIsRefundedUnderThePolicy() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "small", seoulDay(3));

        assertThat(refundBody(payment, false, 200).get("status").asText()).isEqualTo("refunded");

        assertThat(roomPlan(roomId)).isEqualTo("free");
        assertThat(auditDetail(payment.toString(), "payment.refund").get("forced").asBoolean()).isFalse();
        // Answered as it is when asked again.
        assertThat(refundBody(payment, false, 200).get("status").asText()).isEqualTo("refunded");
    }

    @Test
    void aUsedPrepaidPaymentNeedsForce() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        String photo = upload(owner, event);

        assertThat(refundBody(payment, false, 409).get("code").asText()).isEqualTo("PHOTO_UPLOADED");
        assertThat(roomPlan(roomId)).isEqualTo("prepaid");
        assertThat(audit(payment.toString())).isEmpty();

        assertThat(refundBody(payment, true, 200).get("status").asText()).isEqualTo("refunded");

        assertThat(roomPlan(roomId)).isEqualTo("free");
        assertThat(jdbc.sql("SELECT refund_grace_until IS NOT NULL FROM rooms WHERE id = :id")
                .param("id", uuid(roomId))
                .query(Boolean.class)
                .single()).isTrue();
        assertThat(jdbc.sql("SELECT status FROM gatherings WHERE id = :id")
                .param("id", uuid(event))
                .query(String.class)
                .single()).isEqualTo("closed");
        assertUntouched(photo);
        assertThat(auditDetail(payment.toString(), "payment.refund").get("forced").asBoolean()).isTrue();
    }

    @Test
    void forcingAPaymentTheRoomNoLongerRestsOnLeavesTheRoomAlone() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        UUID first = subscribe(roomId);
        renew(roomId);

        assertThat(refundBody(first, false, 409).get("code").asText()).isEqualTo("NOT_IN_FORCE");
        assertThat(refundBody(first, true, 200).get("status").asText()).isEqualTo("refunded");

        assertThat(roomPlan(roomId)).isEqualTo("subscription");
        assertThat(subscriptionStatus(roomId)).isEqualTo("active");
        assertThat(auditDetail(first.toString(), "payment.refund").get("planEnded").asBoolean()).isFalse();
    }

    @Test
    void refundingNeedsAReasonAndAPayment() throws Exception {
        assertError(adminPost("/admin/payments/" + UUID.randomUUID() + "/refund", reason()), 404, "NOT_FOUND");
        assertError(
                adminPost("/admin/payments/" + UUID.randomUUID() + "/refund", Map.of("force", true)),
                400,
                "VALIDATION");
    }

    @Test
    void paymentsAreListedByRoomOrPayer() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "medium", seoulDay(3));

        for (String query : List.of("roomId=" + roomId, "payerId=" + owner.userId())) {
            JsonNode payments = adminGet("/admin/payments?" + query).body().get("payments");
            assertThat(payments.size()).isEqualTo(1);
            assertThat(payments.get(0).get("paymentId").asText()).isEqualTo(payment.toString());
            assertThat(payments.get(0).get("payerId").asText()).isEqualTo(owner.userId());
            assertThat(payments.get(0).get("amount").asInt()).isEqualTo(9900);
        }
        assertError(adminGet("/admin/payments"), 400, "VALIDATION");
    }

    // ---- lookups

    @Test
    void aRoomIsFoundByIdCodeOrName() throws Exception {
        Session owner = newUser("방장");
        String name = "찾을 방 " + UUID.randomUUID().toString().substring(0, 8);
        String roomId = createRoom(owner, name);
        String code = createInvite(owner, roomId);

        for (String query : List.of(roomId, code, name.substring(2).replace(" ", "%20"))) {
            String encoded = query.chars().allMatch(c -> c < 128)
                    ? query
                    : java.net.URLEncoder.encode(query.replace("%20", " "), java.nio.charset.StandardCharsets.UTF_8)
                            .replace("+", "%20");
            JsonNode rooms = adminGet("/admin/rooms?query=" + encoded).body().get("rooms");
            assertThat(list(rooms)).extracting(room -> room.get("id").asText()).containsExactly(roomId);
        }
        // A wildcard is a character like any other.
        assertThat(adminGet("/admin/rooms?query=%25").body().get("rooms").size()).isZero();
        assertError(adminGet("/admin/rooms?query="), 400, "VALIDATION");
    }

    @Test
    void aRoomIsShownWithItsCountsAndPayments() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID payment = prepay(roomId, "small", seoulDay(0));
        Session guest = newGuest("하객", roomId, owner);
        String photo = upload(guest, eventGathering(roomId));

        JsonNode room = adminGet("/admin/rooms/" + roomId).body();

        assertThat(room.get("plan").asText()).isEqualTo("prepaid");
        assertThat(room.get("tier").asText()).isEqualTo("small");
        assertThat(room.get("creator").get("id").asText()).isEqualTo(owner.userId());
        assertThat(room.get("creator").get("nickname").asText()).isEqualTo("방장");
        assertThat(room.get("memberCount").asInt()).isEqualTo(2);
        assertThat(room.get("photoCount").asInt()).isEqualTo(1);
        assertThat(room.get("videoCount").asInt()).isZero();
        assertThat(room.get("bytesStored").asLong())
                .isEqualTo(((Number) photoRow(photo).get("byte_size")).longValue());
        assertThat(room.get("openGathering").get("id").asText()).isEqualTo(eventGathering(roomId));
        assertThat(room.get("payments").get(0).get("paymentId").asText()).isEqualTo(payment.toString());
        assertThat(room.get("subscription").isNull()).isTrue();
        assertThat(room.has("members")).isFalse();
        assertThat(list(adminGet("/admin/rooms/" + roomId + "?members=true").body().get("members")))
                .extracting(member -> member.get("userId").asText())
                .containsExactlyInAnyOrder(owner.userId(), guest.userId());
        assertError(adminGet("/admin/rooms/" + UUID.randomUUID()), 404, "NOT_FOUND");
    }

    @Test
    void aUserIsShownWithoutTheirKakaoId() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        upload(owner, startGathering(owner, roomId));
        String kakaoId = jdbc.sql("SELECT provider_user_id FROM auth_identities WHERE user_id = :id")
                .param("id", uuid(owner.userId()))
                .query(String.class)
                .single();

        JsonNode user = adminGet("/admin/users/" + owner.userId()).body();

        assertThat(user.get("nickname").asText()).isEqualTo("방장");
        assertThat(user.get("status").asText()).isEqualTo("active");
        assertThat(user.get("hasKakao").asBoolean()).isTrue();
        assertThat(user.get("rooms").get(0).get("roomId").asText()).isEqualTo(roomId);
        assertThat(user.get("photoCount").asInt()).isEqualTo(1);
        assertThat(user.get("liveSessionCount").asInt()).isEqualTo(1);
        assertThat(user.toString()).doesNotContain(kakaoId);
        assertError(adminGet("/admin/users/" + UUID.randomUUID()), 404, "NOT_FOUND");
    }

    @Test
    void aPhotoGivesAddressesOnlyWhenAskedAndTheyAreNeverLogged(CapturedOutput output) throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String photo = upload(owner, startGathering(owner, roomId));

        JsonNode plain = adminGet("/admin/photos/" + photo).body();
        assertThat(plain.get("status").asText()).isEqualTo("ready");
        assertThat(plain.get("uploader").get("id").asText()).isEqualTo(owner.userId());
        assertThat(plain.get("roomId").asText()).isEqualTo(roomId);
        assertThat(plain.has("previewUrl")).isFalse();
        assertThat(plain.toString()).doesNotContain("X-Amz-");

        JsonNode viewed = adminGet("/admin/photos/" + photo + "?view=1").body();
        assertThat(viewed.get("previewUrl").asText()).contains("X-Amz-Expires=300");
        assertThat(httpGet(viewed.get("originalUrl").asText()).statusCode()).isEqualTo(200);
        assertThat(output.getAll()).doesNotContain("X-Amz-Signature", "X-Amz-Credential");

        adminPost("/admin/photos/" + photo + "/remove", reason());
        assertThat(adminGet("/admin/photos/" + photo + "?view=1").body().has("previewUrl"))
                .isFalse();
    }

    // ---- numbers

    @Test
    void statsCountWhatIsThere() throws Exception {
        JsonNode before = adminGet("/admin/stats").body();
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gathering = startGathering(owner, roomId);
        String photo = upload(owner, gathering);
        String removed = upload(owner, gathering);
        delete("/v1/photos/" + removed, owner.accessToken(), null);
        report(newGuest("하객", roomId, owner), photo, "reason");

        JsonNode after = adminGet("/admin/stats").body();

        List<List<String>> grown = new ArrayList<>();
        grown.add(List.of("rooms", "free"));
        grown.add(List.of("photos", "ready"));
        grown.add(List.of("photos", "removed"));
        for (List<String> path : grown) {
            assertThat(after.get(path.get(0)).path(path.get(1)).asInt())
                    .isEqualTo(before.get(path.get(0)).path(path.get(1)).asInt() + 1);
        }
        assertThat(after.get("users").path("active").asInt())
                .isEqualTo(before.get("users").path("active").asInt() + 2);
        assertThat(after.get("readyBytes").get("photo").asLong())
                .isEqualTo(before.get("readyBytes").get("photo").asLong()
                        + ((Number) photoRow(photo).get("byte_size")).longValue());
        assertThat(after.get("readyBytes").get("video").asLong()).isNotNegative();
        assertThat(after.get("pendingDeletions").get("count").asInt())
                .isGreaterThanOrEqualTo(before.get("pendingDeletions").get("count").asInt() + 3);
        assertThat(after.get("pendingDeletions").get("oldestDueAt").asText()).isNotBlank();
        assertThat(after.get("openReports").asInt()).isEqualTo(before.get("openReports").asInt() + 1);
    }
}
