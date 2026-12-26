package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/** Joining without login (CLAUDE.md "참여") and what a participant without Kakao may do. */
class GuestTest extends IntegrationTest {

    @Test
    void joiningWithNicknameColorAndAgeMakesAMemberWithASession() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);

        MockHttpServletResponse response = joinRequest(code, "  하객  ");

        Session guest = session(response);
        JsonNode body = json(response);
        assertThat(body.get("user").get("nickname").asText()).isEqualTo("하객");
        assertThat(body.get("user").get("profileColor").asText()).isEqualTo("#3366FF");
        assertThat(body.get("user").get("ageConfirmed").asBoolean()).isTrue();
        assertThat(body.get("user").get("kakaoLinked").asBoolean()).isFalse();
        assertThat(body.get("room").get("id").asText()).isEqualTo(roomId);
        assertThat(body.get("room").get("memberCount").asInt()).isEqualTo(2);
        assertThat(identities(guest.userId())).isZero();

        // The session works, also after a refresh, and joining needs nothing else.
        assertThat(get("/v1/rooms/" + roomId, guest.accessToken()).status()).isEqualTo(200);
        assertThat(session(refresh(guest.refreshToken())).userId()).isEqualTo(guest.userId());
        String gatheringId = startGathering(guest, roomId);
        uploadPhoto(guest, gatheringId);
    }

    @Test
    void theSessionHolderJoinsAnotherRoomWithTheExistingJoin() throws Exception {
        Session owner = newUser("방장");
        String first = createRoom(owner, "첫 방");
        String second = createRoom(owner, "둘째 방");
        Session guest = newGuest("하객", first, owner);

        assertThat(post("/v1/invites/" + createInvite(owner, second) + "/accept", guest.accessToken(), null)
                        .status())
                .isEqualTo(200);

        assertThat(get("/v1/rooms", guest.accessToken()).body().get("rooms").size()).isEqualTo(2);
    }

    @Test
    void invalidInputCreatesNoUser() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);
        int before = userCount();

        Map<String, Object> ok = Map.of("nickname", "하객", "profileColor", "#3366FF", "ageConfirmed", true);
        assertError(join(code, with(ok, "nickname", "   ")), 400, "VALIDATION");
        assertError(join(code, with(ok, "nickname", "가".repeat(21))), 400, "VALIDATION");
        assertError(join(code, with(ok, "profileColor", "red")), 400, "VALIDATION");
        assertError(join(code, with(ok, "profileColor", null)), 400, "VALIDATION");
        assertError(join(code, with(ok, "ageConfirmed", false)), 403, "AGE_NOT_CONFIRMED");
        assertError(join(code, with(ok, "ageConfirmed", null)), 403, "AGE_NOT_CONFIRMED");

        assertThat(userCount()).isEqualTo(before);
    }

    @Test
    void theJoinRulesOfTheInviteApplyAndARefusalLeavesNoUserBehind() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "작은 방");
        String replaced = createInvite(owner, roomId);
        String code = createInvite(owner, roomId);
        jdbc.sql("UPDATE rooms SET max_members = 2 WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        newGuest("첫 하객", roomId, owner);
        code = createInvite(owner, roomId);
        int before = userCount();

        assertError(asResponse(joinRequest(code, "둘째")), 409, "ROOM_FULL");
        assertError(asResponse(joinRequest(replaced, "둘째")), 410, "INVITE_INVALID");
        assertError(asResponse(joinRequest("NoSuchCode12", "둘째")), 404, "NOT_FOUND");
        jdbc.sql("UPDATE invites SET expires_at = now() - interval '1 second' WHERE code = :code")
                .param("code", code)
                .update();
        assertError(asResponse(joinRequest(code, "둘째")), 410, "INVITE_INVALID");

        assertThat(userCount()).isEqualTo(before);
    }

    @Test
    void creatingARoomNeedsALinkedKakaoAccount() throws Exception {
        Session owner = newUser("방장");
        Session guest = newGuest("하객", createRoom(owner, "우리 방"), owner);

        assertError(post("/v1/rooms", guest.accessToken(), Map.of("name", "내 방")), 403, "KAKAO_REQUIRED");
    }

    @Test
    void theInvitePreviewNeedsNoSessionAndThereIsNoServerLandingPage() throws Exception {
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "우리 방"));

        Response preview = get("/v1/invites/" + code, null);

        assertThat(preview.body().get("roomName").asText()).isEqualTo("우리 방");
        assertThat(preview.body().get("valid").asBoolean()).isTrue();
        for (String path : new String[] {
            "/i/" + code, "/.well-known/apple-app-site-association", "/.well-known/assetlinks.json"
        }) {
            assertThat(exchange(HttpMethod.GET, path, null, Map.of(), null).getStatus())
                    .isEqualTo(404);
        }
    }

    @Test
    void theRemovedPushAndNotificationEndpointsAreGone() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        assertError(
                post("/v1/devices", owner.accessToken(), Map.of("platform", "ios", "pushToken", "dummy")),
                404,
                "NOT_FOUND");
        assertError(
                patch("/v1/rooms/" + roomId + "/notifications", owner.accessToken(), Map.of("gathering", false)),
                404,
                "NOT_FOUND");
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().has("notifications")).isFalse();
    }

    private Response join(String code, Map<String, Object> body) throws Exception {
        return post("/v1/invites/" + code + "/join", null, body);
    }

    private static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private int userCount() {
        return jdbc.sql("SELECT count(*) FROM users").query(Integer.class).single();
    }

    private int identities(String userId) {
        return jdbc.sql("SELECT count(*) FROM auth_identities WHERE user_id = :id")
                .param("id", UUID.fromString(userId))
                .query(Integer.class)
                .single();
    }
}
