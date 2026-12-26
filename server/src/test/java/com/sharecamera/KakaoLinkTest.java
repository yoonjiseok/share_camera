package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Linking Kakao to a participant without login, and merging that participant into the one the
 * Kakao account already belongs to.
 */
class KakaoLinkTest extends IntegrationTest {

    @Test
    void linkingAnUnusedKakaoAccountKeepsTheParticipant() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session guest = newGuest("하객", roomId, owner);
        String kakaoId = uniqueProviderUserId();

        MockHttpServletResponse response = link(guest, kakaoId);

        Session linked = session(response);
        assertThat(linked.userId()).isEqualTo(guest.userId());
        assertThat(json(response).get("merged").asBoolean()).isFalse();
        assertThat(json(response).get("user").get("kakaoLinked").asBoolean()).isTrue();
        assertThat(login(kakaoId).userId()).isEqualTo(guest.userId());
        assertThat(post("/v1/rooms", linked.accessToken(), Map.of("name", "내 방")).status())
                .isEqualTo(200);
        // Linking the same account again changes nothing.
        assertThat(json(link(linked, kakaoId)).get("merged").asBoolean()).isFalse();
    }

    @Test
    void aParticipantWithAnotherKakaoAccountCannotBeLinkedOrMerged() throws Exception {
        String otherKakao = uniqueProviderUserId();
        Session other = login(otherKakao);
        Session me = newUser("나");

        assertError(asResponse(link(me, otherKakao)), 409, "KAKAO_ALREADY_LINKED");
        assertError(asResponse(link(me, uniqueProviderUserId())), 409, "KAKAO_ALREADY_LINKED");
        assertThat(userStatus(me.userId())).isEqualTo("active");
        assertThat(userStatus(other.userId())).isEqualTo("active");
    }

    @Test
    void linkingNeedsASessionAndAGoodCode() throws Exception {
        Session owner = newUser("방장");
        Session guest = newGuest("하객", createRoom(owner, "우리 방"), owner);

        assertError(
                post("/v1/me/kakao", null, Map.of("code", "valid:x", "redirectUri", REDIRECT_URI)),
                401,
                "UNAUTHORIZED");
        assertError(
                post("/v1/me/kakao", guest.accessToken(), Map.of("code", "bad", "redirectUri", REDIRECT_URI)),
                401,
                "UNAUTHORIZED");
        assertError(post("/v1/me/kakao", guest.accessToken(), Map.of("code", "valid:x")), 400, "VALIDATION");
    }

    @Test
    void mergingMovesMembershipsKeepingTheEarliestJoinAndRespectingLeftAt() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session owner = newUser("방장");
        Session main = login(kakaoId);
        patch("/v1/me", main.accessToken(), Map.of("nickname", "본계정", "ageConfirmed", true));

        String onlyGuest = createRoom(owner, "하객만");
        String both = createRoom(owner, "둘 다");
        String guestLeft = createRoom(owner, "하객은 나감");
        String bothLeft = createRoom(owner, "둘 다 나감");
        Session guest = newGuest("하객", onlyGuest, owner);
        join(guest, both, owner);
        join(main, both, owner);
        join(guest, guestLeft, owner);
        join(main, guestLeft, owner);
        post("/v1/rooms/" + guestLeft + "/leave", guest.accessToken(), null);
        join(guest, bothLeft, owner);
        join(main, bothLeft, owner);
        post("/v1/rooms/" + bothLeft + "/leave", guest.accessToken(), null);
        post("/v1/rooms/" + bothLeft + "/leave", main.accessToken(), null);
        jdbc.sql("UPDATE room_members SET joined_at = now() - interval '9 days' WHERE room_id = :room AND user_id = :user")
                .param("room", UUID.fromString(both))
                .param("user", UUID.fromString(guest.userId()))
                .update();

        MockHttpServletResponse response = link(guest, kakaoId);

        Session merged = session(response);
        assertThat(json(response).get("merged").asBoolean()).isTrue();
        assertThat(merged.userId()).isEqualTo(main.userId());
        assertThat(json(response).get("user").get("nickname").asText()).isEqualTo("본계정");
        assertThat(member(onlyGuest, main.userId())).containsEntry("active", true);
        assertThat(member(both, main.userId())).containsEntry("active", true).containsEntry("old", true);
        assertThat(member(guestLeft, main.userId())).containsEntry("active", true);
        assertThat(member(bothLeft, main.userId())).containsEntry("active", false);
        assertThat(count("SELECT count(*) FROM room_members WHERE user_id = :id", guest.userId()))
                .isZero();
        assertThat(get("/v1/rooms/" + onlyGuest, merged.accessToken()).status()).isEqualTo(200);

        // The guest is gone: access token, recovery password and identity; its browser sessions are the merged user's.
        assertThat(userStatus(guest.userId())).isEqualTo("deleted");
        assertError(get("/v1/me", guest.accessToken()), 401, "UNAUTHORIZED");
        assertThat(session(refresh(guest.refreshToken())).userId()).isEqualTo(main.userId());
    }

    @Test
    void mergingMovesPhotosAndResolvesTheSameFileInTheSameGathering() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session main = login(kakaoId);
        patch("/v1/me", main.accessToken(), Map.of("nickname", "본계정", "ageConfirmed", true));
        join(main, roomId, owner);
        Session guest = newGuest("하객", roomId, owner);
        String gatheringId = startGathering(owner, roomId);

        String sameReady = newHash();
        String keptMine = upload(main, gatheringId, sameReady);
        String duplicate = upload(guest, gatheringId, sameReady);
        // The guest's file is ready, the main account's is still pending: the ready one stays.
        String halfHash = newHash();
        String pendingOfMain = startUpload(main, gatheringId, halfHash, "picker")
                .body().get("photo").get("id").asText();
        String readyOfGuest = upload(guest, gatheringId, halfHash);
        String onlyGuest = upload(guest, gatheringId, newHash());
        String removedOfGuest = upload(guest, gatheringId, newHash());
        delete("/v1/photos/" + removedOfGuest, guest.accessToken(), null);
        put("/v1/photos/" + duplicate + "/heart", owner.accessToken(), null);

        session(link(guest, kakaoId));

        assertThat(photoStatus(keptMine)).isEqualTo("ready");
        assertThat(photoStatus(duplicate)).isEqualTo("removed");
        assertThat(queuedDeletions(duplicate)).isEqualTo(3);
        assertThat(queuedDeletions(keptMine)).isZero();
        assertThat(photoStatus(pendingOfMain)).isEqualTo("removed");
        assertThat(photoStatus(readyOfGuest)).isEqualTo("ready");
        assertThat(queuedDeletions(readyOfGuest)).isZero();
        assertThat(queuedDeletions(onlyGuest)).isZero();
        assertThat(count("SELECT count(*) FROM photos WHERE uploader_id = :id", guest.userId()))
                .isZero();
        assertThat(photoRow(removedOfGuest).get("uploader_id")).hasToString(main.userId());
        // The heart given to the duplicate is on the photo that stayed.
        assertThat(photoRow(keptMine).get("heart_count")).isEqualTo(1);
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoCount").asInt())
                .isEqualTo(3);
        assertThat(jdbc.sql("SELECT photo_count FROM gatherings WHERE id = :id")
                        .param("id", UUID.fromString(gatheringId))
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
    }

    @Test
    void mergingDeduplicatesHeartsBlocksAndMovesReports() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session other = newUser("다른 친구");
        join(other, roomId, owner);
        Session main = login(kakaoId);
        patch("/v1/me", main.accessToken(), Map.of("nickname", "본계정", "ageConfirmed", true));
        join(main, roomId, owner);
        Session guest = newGuest("하객", roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String both = upload(owner, gatheringId, newHash());
        String guestOnly = upload(owner, gatheringId, newHash());
        String guestsPhoto = upload(guest, gatheringId, newHash());
        put("/v1/photos/" + both + "/heart", main.accessToken(), null);
        put("/v1/photos/" + both + "/heart", guest.accessToken(), null);
        put("/v1/photos/" + guestOnly + "/heart", guest.accessToken(), null);
        put("/v1/blocks/" + owner.userId(), main.accessToken(), null);
        put("/v1/blocks/" + owner.userId(), guest.accessToken(), null);
        put("/v1/blocks/" + main.userId(), guest.accessToken(), null);
        put("/v1/blocks/" + guest.userId(), main.accessToken(), null);
        put("/v1/blocks/" + guest.userId(), other.accessToken(), null);
        put("/v1/blocks/" + main.userId(), other.accessToken(), null);
        post("/v1/reports", guest.accessToken(), Map.of("photoId", both, "reason", "test"));
        post("/v1/reports", other.accessToken(), Map.of("photoId", guestsPhoto, "reason", "test"));

        session(link(guest, kakaoId));

        assertThat(photoRow(both).get("heart_count")).isEqualTo(1);
        assertThat(photoRow(guestOnly).get("heart_count")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM hearts WHERE user_id = :id", main.userId()))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM hearts WHERE user_id = :id", guest.userId()))
                .isZero();
        assertThat(blockedBy(main.userId())).containsExactly(owner.userId());
        assertThat(blockedBy(guest.userId())).isEmpty();
        assertThat(blockedBy(other.userId())).containsExactly(main.userId());
        assertThat(count("SELECT count(*) FROM reports WHERE reporter_id = :id", main.userId()))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM reports WHERE target_user_id = :id", main.userId()))
                .isEqualTo(1);
    }

    @Test
    void mergingIntoASubscriberUnlocksTheRoomsTheyNowBelongTo() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session main = login(kakaoId);
        subscribe(main);
        Session guest = newGuest("하객", roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        JsonNode locked = uploadPhoto(owner, gatheringId);
        assertThat(locked.get("locked").asBoolean()).isTrue();

        session(link(guest, kakaoId));

        assertThat(photoLocked(locked.get("id").asText())).isFalse();
    }

    @Test
    void linkingKakaoEndsPasswordRecovery() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        // Linked without a merge.
        Session alone = newGuest("혼자", roomId, owner);
        setPin(alone, "482915");
        session(link(alone, uniqueProviderUserId()));
        // Merged into an existing account.
        String kakaoId = uniqueProviderUserId();
        Session main = login(kakaoId);
        Session guest = newGuest("하객", roomId, owner);
        setPin(guest, "482915");
        session(link(guest, kakaoId));
        String code = createInvite(owner, roomId);

        for (String id : new String[] {alone.userId(), main.userId(), guest.userId()}) {
            assertThat(count("SELECT count(*) FROM users WHERE id = :id AND pin_hash IS NULL", id))
                    .isEqualTo(1);
        }
        assertThat(get("/v1/invites/" + code + "/members-with-pin", null).body().get("members").size())
                .isZero();
        assertError(recover(code, alone.userId(), "482915"), 401, "UNAUTHORIZED");
        assertError(recover(code, main.userId(), "482915"), 401, "UNAUTHORIZED");
    }

    private void setPin(Session user, String pin) throws Exception {
        assertThat(put("/v1/me/pin", user.accessToken(), Map.of("pin", pin)).status()).isEqualTo(204);
    }

    private Response recover(String code, String userId, String pin) throws Exception {
        return post("/v1/invites/" + code + "/recover", null, Map.of("userId", userId, "pin", pin));
    }

    private MockHttpServletResponse link(Session user, String kakaoId) throws Exception {
        return exchange(
                HttpMethod.POST,
                "/v1/me/kakao",
                Map.of("code", "valid:" + kakaoId, "redirectUri", REDIRECT_URI),
                Map.of("Authorization", "Bearer " + user.accessToken()),
                null);
    }

    private String upload(Session uploader, String gatheringId, String hash) throws Exception {
        Response started = startUpload(uploader, gatheringId, hash, "picker");
        putFiles(started.body().get("uploads"));
        String id = started.body().get("photo").get("id").asText();
        assertThat(post("/v1/photos/" + id + "/complete", uploader.accessToken(), null).status())
                .isEqualTo(200);
        return id;
    }

    private Map<String, Object> member(String roomId, String userId) {
        return jdbc.sql("""
                        SELECT left_at IS NULL AS active, joined_at < now() - interval '8 days' AS old
                          FROM room_members WHERE room_id = :room AND user_id = :user
                        """)
                .param("room", UUID.fromString(roomId))
                .param("user", UUID.fromString(userId))
                .query()
                .singleRow();
    }

    private String userStatus(String userId) {
        return jdbc.sql("SELECT status FROM users WHERE id = :id")
                .param("id", UUID.fromString(userId))
                .query(String.class)
                .single();
    }

    private List<String> blockedBy(String userId) {
        return jdbc.sql("SELECT blocked_id::text FROM blocks WHERE blocker_id = :id")
                .param("id", UUID.fromString(userId))
                .query(String.class)
                .list();
    }

    private int count(String sql, String id) {
        return jdbc.sql(sql).param("id", UUID.fromString(id)).query(Integer.class).single();
    }
}
