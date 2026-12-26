package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * "Enter with Kakao": a person without a session opens an invite link, logs in with Kakao,
 * confirms their age (with nickname and colour) and accepts the invite.
 */
class KakaoEntryTest extends IntegrationTest {

    private record Room(Session creator, String id, String code) {}

    @Test
    void aNewKakaoUserConfirmsTheirAgeAndAcceptsTheInvite() throws Exception {
        Room room = room();
        Session me = login(uniqueProviderUserId());
        assertThat(me.isNewUser()).isTrue();

        // Nothing is skipped: the age confirmation comes before entering.
        assertError(accept(room, me), 403, "AGE_NOT_CONFIRMED");
        assertThat(profile(me, Map.of("nickname", "지수", "profileColor", "#3366FF", "ageConfirmed", true)).status())
                .isEqualTo(200);
        assertThat(accept(room, me).status()).isEqualTo(200);

        JsonNode member = member(room, me);
        assertThat(member.get("nickname").asText()).isEqualTo("지수");
        assertThat(member.get("profileColor").asText()).isEqualTo("#3366FF");
        assertThat(get("/v1/me", me.accessToken()).body().get("kakaoLinked").asBoolean()).isTrue();
    }

    @Test
    void theMemberCapApplies() throws Exception {
        Room room = room();
        for (int i = 0; i < 5; i++) {
            assertThat(joinRequest(room.code(), "하객" + i).getStatus()).isEqualTo(200);
        }

        assertError(accept(room, newUser("일곱 번째")), 409, "ROOM_FULL");
    }

    @Test
    void aTakenNicknameIsRefusedUntilItIsChanged() throws Exception {
        Room room = room();
        // Not newGuest: that makes a new link, which would end the room's code.
        assertThat(joinRequest(room.code(), "지수").getStatus()).isEqualTo(200);
        Session me = newUser("지수");

        assertError(accept(room, me), 409, "NICKNAME_TAKEN");
        assertThat(profile(me, Map.of("nickname", "민지")).status()).isEqualTo(200);
        assertThat(accept(room, me).status()).isEqualTo(200);
    }

    @Test
    void membersWithoutANicknameDoNotCollideAndAreListedWithNone() throws Exception {
        Room room = room();
        Session first = login(uniqueProviderUserId());
        Session second = login(uniqueProviderUserId());
        for (Session unnamed : new Session[] {first, second}) {
            assertThat(profile(unnamed, Map.of("ageConfirmed", true)).status()).isEqualTo(200);
            assertThat(accept(room, unnamed).status()).isEqualTo(200);
        }

        assertThat(member(room, first).get("nickname").isNull()).isTrue();
        assertThat(member(room, second).get("nickname").isNull()).isTrue();
        // Naming themselves later follows the usual rule.
        assertThat(profile(first, Map.of("nickname", "지수")).status()).isEqualTo(200);
        assertError(profile(second, Map.of("nickname", "지수")), 409, "NICKNAME_TAKEN");
    }

    @Test
    void aKickedKakaoAccountStaysOutAlsoWithANewLink() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session me = login(kakaoId);
        profile(me, Map.of("nickname", "지수", "profileColor", "#3366FF", "ageConfirmed", true));
        assertThat(accept(room, me).status()).isEqualTo(200);
        assertThat(post(
                                "/v1/rooms/" + room.id() + "/members/" + me.userId() + "/kick",
                                room.creator().accessToken(),
                                Map.of("removePhotos", false))
                        .status())
                .isEqualTo(200);

        Session again = login(kakaoId);

        assertThat(again.userId()).isEqualTo(me.userId());
        assertError(accept(room, again), 403, "KICKED_FROM_ROOM");
        String newer = post("/v1/rooms/" + room.id() + "/invites", room.creator().accessToken(), null)
                .body().get("code").asText();
        assertError(accept(new Room(room.creator(), room.id(), newer), again), 403, "KICKED_FROM_ROOM");
    }

    @Test
    void thePasswordEndpointsAreGone() throws Exception {
        Room room = room();
        String token = room.creator().accessToken();

        assertError(put("/v1/me/pin", token, Map.of("pin", "482915")), 404, "NOT_FOUND");
        assertError(get("/v1/invites/" + room.code() + "/members-with-pin", token), 404, "NOT_FOUND");
        assertError(post("/v1/invites/" + room.code() + "/recover", token, Map.of()), 404, "NOT_FOUND");
        // Without a session they are no longer public either.
        assertError(post("/v1/invites/" + room.code() + "/recover", null, Map.of()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", token).body().has("hasPin")).isFalse();
    }

    private Room room() throws Exception {
        Session creator = newUser("방장");
        String id = createRoom(creator, "우리 방");
        return new Room(creator, id, createInvite(creator, id));
    }

    private Response accept(Room room, Session who) throws Exception {
        return post("/v1/invites/" + room.code() + "/accept", who.accessToken(), null);
    }

    private Response profile(Session who, Map<String, Object> changes) throws Exception {
        return patch("/v1/me", who.accessToken(), changes);
    }

    private JsonNode member(Room room, Session who) throws Exception {
        JsonNode members = get("/v1/rooms/" + room.id() + "/members", room.creator().accessToken())
                .body()
                .get("members");
        for (JsonNode member : members) {
            if (member.get("userId").asText().equals(who.userId())) {
                return member;
            }
        }
        throw new AssertionError("not a member");
    }
}
