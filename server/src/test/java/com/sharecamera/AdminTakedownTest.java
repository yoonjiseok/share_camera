package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Taking content, rooms and accounts down. Batches are tiny so that several are needed. */
class AdminTakedownTest extends AdminSupport {

    @DynamicPropertySource
    static void batchProperties(DynamicPropertyRegistry registry) {
        registry.add("app.moderation.removal-batch-size", () -> 2);
    }

    private record Room(Session owner, Session guest, String id, String gatheringId) {}

    private Room room() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session guest = newGuest("하객", roomId, owner);
        return new Room(owner, guest, roomId, startGathering(owner, roomId));
    }

    private int gatheringPhotoCount(String gatheringId) {
        return jdbc.sql("SELECT photo_count FROM gatherings WHERE id = :id")
                .param("id", uuid(gatheringId))
                .query(Integer.class)
                .single();
    }

    @Test
    void removingOnePhotoTakesExactlyThatOne() throws Exception {
        Room room = room();
        String bad = upload(room.guest(), room.gatheringId());
        String sameUploader = upload(room.guest(), room.gatheringId());
        String other = upload(room.owner(), room.gatheringId());

        Response response = adminPost("/admin/photos/" + bad + "/remove", reason());

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().get("removed").asInt()).isEqualTo(1);
        assertTakenOut(bad, "operator_removed");
        assertThat(photoRow(bad).get("removed_by")).isNull();
        assertUntouched(sameUploader);
        assertUntouched(other);
        assertThat(gatheringPhotoCount(room.gatheringId())).isEqualTo(2);
        assertThat(auditDetail(bad, "photo.remove").get("removed").asInt()).isEqualTo(1);

        // Again: nothing more to do, and that is on record too.
        assertThat(adminPost("/admin/photos/" + bad + "/remove", reason()).body().get("removed").asInt())
                .isZero();
        assertThat(audit(bad)).hasSize(2);
    }

    @Test
    void removingNeedsAReasonAndAPhoto() throws Exception {
        Room room = room();
        String photo = upload(room.owner(), room.gatheringId());

        assertError(adminPost("/admin/photos/" + photo + "/remove", Map.of()), 400, "VALIDATION");
        assertError(adminPost("/admin/photos/" + photo + "/remove", null), 400, "VALIDATION");
        assertError(adminPost("/admin/photos/" + UUID.randomUUID() + "/remove", reason()), 404, "NOT_FOUND");
        assertUntouched(photo);
        assertThat(audit(photo)).isEmpty();
    }

    @Test
    void removingAPendingVideoAlsoAbortsItsUpload() throws Exception {
        Room room = room();
        String pending = uploadFilesOnly(room.guest(), room.gatheringId());
        jdbc.sql("UPDATE photos SET upload_id = 'dummy-upload' WHERE id = :id")
                .param("id", uuid(pending))
                .update();

        assertThat(adminPost("/admin/photos/" + pending + "/remove", reason()).status()).isEqualTo(200);

        assertThat(photoStatus(pending)).isEqualTo("removed");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM storage_deletions d JOIN photos p ON d.object_key = p.original_key
                         WHERE p.id = :id AND d.upload_id = 'dummy-upload' AND d.reason = 'operator_removed'
                        """)
                .param("id", uuid(pending))
                .query(Integer.class)
                .single()).isEqualTo(1);
    }

    @Test
    void removingAPhotoOfAFullFreeRoomUnlocksTheOldestLockedOne() throws Exception {
        Room room = room();
        String first = upload(room.owner(), room.gatheringId());
        seedReadyPhotos(room.gatheringId(), room.owner(), 99);
        String locked = upload(room.owner(), room.gatheringId());
        assertThat(photoLocked(locked)).isTrue();

        adminPost("/admin/photos/" + first + "/remove", reason());

        assertThat(photoLocked(locked)).isFalse();
    }

    @Test
    void removingAPersonsPhotosInOneRoomTouchesNoOtherRoomOrPerson() throws Exception {
        Room room = room();
        Session otherOwner = newUser("다른방장");
        String otherId = createRoom(otherOwner, "다른 방");
        join(room.guest(), otherId, otherOwner);
        String otherGathering = startGathering(otherOwner, otherId);
        List<String> gone = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            gone.add(upload(room.guest(), room.gatheringId()));
        }
        String ownersHere = upload(room.owner(), room.gatheringId());
        String guestsElsewhere = upload(room.guest(), otherGathering);

        Response response = adminPost(
                "/admin/users/" + room.guest().userId() + "/remove-photos", Map.of("roomId", room.id()));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().get("removed").asInt()).isEqualTo(5);
        gone.forEach(id -> assertTakenOut(id, "operator_removed"));
        assertUntouched(ownersHere);
        assertUntouched(guestsElsewhere);
        JsonNode detail = auditDetail(room.guest().userId(), "user.remove_photos");
        assertThat(detail.get("removed").asInt()).isEqualTo(5);
        assertThat(detail.get("roomId").asText()).isEqualTo(room.id());

        // Everywhere.
        assertThat(adminPost("/admin/users/" + room.guest().userId() + "/remove-photos", null)
                        .body()
                        .get("removed")
                        .asInt())
                .isEqualTo(1);
        assertTakenOut(guestsElsewhere, "operator_removed");
        assertUntouched(ownersHere);
    }

    @Test
    void removingPhotosOfNobodyOrOfAnUnknownRoomIsRefused() throws Exception {
        Room room = room();
        String photo = upload(room.guest(), room.gatheringId());

        assertError(adminPost("/admin/users/" + UUID.randomUUID() + "/remove-photos", null), 404, "NOT_FOUND");
        assertError(
                adminPost(
                        "/admin/users/" + room.guest().userId() + "/remove-photos",
                        Map.of("roomId", UUID.randomUUID())),
                404,
                "NOT_FOUND");
        assertUntouched(photo);
    }

    @Test
    void deletingARoomTakesItsPhotosAndNoOthers() throws Exception {
        Room room = room();
        Room other = room();
        List<String> gone = List.of(
                upload(room.owner(), room.gatheringId()),
                upload(room.guest(), room.gatheringId()),
                upload(room.guest(), room.gatheringId()));
        String kept = upload(other.owner(), other.gatheringId());

        Response response = adminPost("/admin/rooms/" + room.id() + "/delete", null);

        assertThat(response.status()).isEqualTo(200);
        gone.forEach(id -> assertTakenOut(id, "creator_removed"));
        assertUntouched(kept);
        assertError(get("/v1/rooms/" + room.id(), room.guest().accessToken()), 410, "ROOM_DELETED");
        assertThat(get("/v1/rooms/" + other.id(), other.owner().accessToken()).status()).isEqualTo(200);
        assertThat(auditDetail(room.id(), "room.delete").isObject()).isTrue();
        assertThat(audit(other.id())).isEmpty();
    }

    @Test
    void aRoomWhoseCreatorWithdrewCanStillBeDeleted() throws Exception {
        Room room = room();
        String photo = upload(room.guest(), room.gatheringId());
        assertThat(delete("/v1/me", room.owner().accessToken(), null).status()).isEqualTo(204);

        assertThat(adminPost("/admin/rooms/" + room.id() + "/delete", null).status()).isEqualTo(200);

        assertThat(photoStatus(photo)).isEqualTo("removed");
    }

    @Test
    void aSubscribedRoomIsNotDeleted() throws Exception {
        Room room = room();
        subscribe(room.id());
        String photo = upload(room.guest(), room.gatheringId());

        assertError(adminPost("/admin/rooms/" + room.id() + "/delete", null), 409, "SUBSCRIPTION_ACTIVE");

        assertUntouched(photo);
        assertThat(audit(room.id())).isEmpty();
        assertThat(get("/v1/rooms/" + room.id(), room.owner().accessToken()).status()).isEqualTo(200);
    }

    @Test
    void deletingAUserIsTheWithdrawalOfThatPersonOnly() throws Exception {
        Room room = room();
        String owners = upload(room.owner(), room.gatheringId());
        String guests = upload(room.guest(), room.gatheringId());
        Session leaving = newUser("떠날이");
        join(leaving, room.id(), room.owner());
        String theirs = upload(leaving, room.gatheringId());
        String kakaoId = jdbc.sql("SELECT provider_user_id FROM auth_identities WHERE user_id = :id")
                .param("id", uuid(leaving.userId()))
                .query(String.class)
                .single();

        Response response = adminPost("/admin/users/" + leaving.userId() + "/delete", null);

        assertThat(response.status()).isEqualTo(200);
        assertTakenOut(theirs, "withdrawn");
        assertUntouched(owners);
        assertUntouched(guests);
        Map<String, Object> user = jdbc.sql("SELECT status, nickname FROM users WHERE id = :id")
                .param("id", uuid(leaving.userId()))
                .query()
                .singleRow();
        assertThat(user.get("status")).isEqualTo("deleted");
        assertThat(user.get("nickname")).isNull();
        for (String table : List.of("auth_identities", "refresh_tokens")) {
            assertThat(jdbc.sql("SELECT count(*) FROM " + table + " WHERE user_id = :id")
                    .param("id", uuid(leaving.userId()))
                    .query(Integer.class)
                    .single()).isZero();
        }
        assertThat(providerAccounts.kakaoUnlinked).contains(kakaoId);
        assertError(get("/v1/me", leaving.accessToken()), 401, "UNAUTHORIZED");
        assertThat(audit(leaving.userId())).hasSize(1);
        assertThat((String) audit(leaving.userId()).get(0).get("detail")).doesNotContain(kakaoId, "떠날이");

        // Again: nothing more to do.
        assertThat(adminPost("/admin/users/" + leaving.userId() + "/delete", null).status()).isEqualTo(200);
    }

    @Test
    void aPayerOfASubscriptionIsNotDeleted() throws Exception {
        Room room = room();
        subscribe(room.id());
        String photo = upload(room.owner(), room.gatheringId());

        assertError(
                adminPost("/admin/users/" + room.owner().userId() + "/delete", null), 409, "SUBSCRIPTION_ACTIVE");

        assertUntouched(photo);
        assertThat(audit(room.owner().userId())).isEmpty();
        assertThat(get("/v1/me", room.owner().accessToken()).status()).isEqualTo(200);
    }

    @Test
    void revokingSessionsSignsOutThatPersonOnly() throws Exception {
        Room room = room();
        String photo = upload(room.guest(), room.gatheringId());

        Response response = adminPost("/admin/users/" + room.guest().userId() + "/sessions/revoke", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().get("revoked").asInt()).isEqualTo(1);
        assertError(get("/v1/me", room.guest().accessToken()), 401, "UNAUTHORIZED");
        assertThat(refresh(room.guest().refreshToken()).getStatus()).isEqualTo(401);
        assertThat(get("/v1/me", room.owner().accessToken()).status()).isEqualTo(200);
        assertUntouched(photo);
        assertThat(audit(room.guest().userId())).hasSize(1);
        assertError(adminPost("/admin/users/" + UUID.randomUUID() + "/sessions/revoke", null), 404, "NOT_FOUND");
    }
}
