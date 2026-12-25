package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InviteTest extends IntegrationTest {

    @Test
    void inviteHasUrlAndExpiresAfterTheConfiguredDuration() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        Response invite = post("/v1/rooms/" + roomId + "/invites", owner.accessToken(), null);

        assertThat(invite.status()).isEqualTo(200);
        String code = invite.body().get("code").asText();
        assertThat(invite.body().get("url").asText()).isEqualTo("https://invite.test/i/" + code);
        Instant expiresAt = Instant.parse(invite.body().get("expiresAt").asText());
        assertThat(Duration.between(Instant.now(), expiresAt))
                .isBetween(Duration.ofDays(7).minusMinutes(1), Duration.ofDays(7));
    }

    @Test
    void previewNeedsNoLogin() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "미리보기 방");
        String code = createInvite(owner, roomId);

        Response preview = get("/v1/invites/" + code, null);

        assertThat(preview.status()).isEqualTo(200);
        assertThat(preview.body().get("roomName").asText()).isEqualTo("미리보기 방");
        assertThat(preview.body().get("memberCount").asInt()).isEqualTo(1);
        assertThat(preview.body().get("valid").asBoolean()).isTrue();
    }

    @Test
    void unknownCodeIsNotFound() throws Exception {
        Session user = newUser("사용자");

        assertError(get("/v1/invites/nosuchcode", null), 404, "NOT_FOUND");
        assertError(post("/v1/invites/nosuchcode/accept", user.accessToken(), null), 404, "NOT_FOUND");
    }

    @Test
    void acceptRequiresLogin() throws Exception {
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "우리 방"));

        assertError(post("/v1/invites/" + code + "/accept", null, null), 401, "UNAUTHORIZED");
    }

    @Test
    void acceptJoinsTheRoomAndIsIdempotent() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);

        Response first = post("/v1/invites/" + code + "/accept", friend.accessToken(), null);
        Response second = post("/v1/invites/" + code + "/accept", friend.accessToken(), null);

        assertThat(first.status()).isEqualTo(200);
        assertThat(first.body().get("id").asText()).isEqualTo(roomId);
        assertThat(first.body().get("memberCount").asInt()).isEqualTo(2);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.body().get("memberCount").asInt()).isEqualTo(2);
        assertThat(get("/v1/rooms/" + roomId, friend.accessToken()).body().get("members")).hasSize(2);
    }

    @Test
    void expiredInviteIsRejected() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);
        jdbc.sql("UPDATE invites SET expires_at = now() - interval '1 second' WHERE code = :code")
                .param("code", code)
                .update();

        assertError(post("/v1/invites/" + code + "/accept", friend.accessToken(), null), 410, "INVITE_INVALID");
        assertThat(get("/v1/invites/" + code, null).body().get("valid").asBoolean()).isFalse();
        assertError(get("/v1/rooms/" + roomId, friend.accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void currentInviteIsCreatedOnceAndThenReused() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("남");
        String roomId = createRoom(owner, "우리 방");

        Response first = get("/v1/rooms/" + roomId + "/invite", owner.accessToken());
        Response second = get("/v1/rooms/" + roomId + "/invite", owner.accessToken());

        assertThat(first.status()).isEqualTo(200);
        String code = first.body().get("code").asText();
        assertThat(second.body().get("code").asText()).isEqualTo(code);
        assertThat(get("/v1/invites/" + code, null).body().get("valid").asBoolean()).isTrue();
        assertError(get("/v1/rooms/" + roomId + "/invite", outsider.accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void currentInviteFollowsReplacementAndExpiry() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String replaced = createInvite(owner, roomId);
        String latest = createInvite(owner, roomId);

        assertThat(get("/v1/rooms/" + roomId + "/invite", owner.accessToken()).body().get("code").asText())
                .isEqualTo(latest)
                .isNotEqualTo(replaced);

        jdbc.sql("UPDATE invites SET expires_at = now() - interval '1 second' WHERE code = :code")
                .param("code", latest)
                .update();
        assertThat(get("/v1/rooms/" + roomId + "/invite", owner.accessToken()).body().get("code").asText())
                .isNotEqualTo(latest);
    }

    @Test
    void creatingANewInviteRevokesThePreviousOne() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        String oldCode = createInvite(owner, roomId);
        String newCode = createInvite(owner, roomId);

        assertThat(newCode).isNotEqualTo(oldCode);
        assertError(post("/v1/invites/" + oldCode + "/accept", friend.accessToken(), null), 410, "INVITE_INVALID");
        assertThat(get("/v1/invites/" + oldCode, null).body().get("valid").asBoolean()).isFalse();
        assertThat(post("/v1/invites/" + newCode + "/accept", friend.accessToken(), null).status())
                .isEqualTo(200);
    }

    @Test
    void fullRoomRejectsNewMembers() throws Exception {
        Session owner = newUser("방장");
        Session second = newUser("둘째");
        Session third = newUser("셋째");
        String roomId = createRoom(owner, "작은 방");
        jdbc.sql("UPDATE rooms SET max_members = 2 WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        String code = createInvite(owner, roomId);

        assertThat(post("/v1/invites/" + code + "/accept", second.accessToken(), null).status())
                .isEqualTo(200);
        assertError(post("/v1/invites/" + code + "/accept", third.accessToken(), null), 409, "ROOM_FULL");

        // An existing member accepting again is still fine in a full room.
        assertThat(post("/v1/invites/" + code + "/accept", second.accessToken(), null).status())
                .isEqualTo(200);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("memberCount").asInt())
                .isEqualTo(2);
    }

    @Test
    void rejoinAfterLeavingClearsLeftAt() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);
        post("/v1/invites/" + code + "/accept", friend.accessToken(), null);
        assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status())
                .isEqualTo(204);

        Response rejoined = post("/v1/invites/" + code + "/accept", friend.accessToken(), null);

        assertThat(rejoined.status()).isEqualTo(200);
        assertThat(rejoined.body().get("memberCount").asInt()).isEqualTo(2);
        assertThat(get("/v1/rooms/" + roomId, friend.accessToken()).status()).isEqualTo(200);
        int rows = jdbc.sql("SELECT count(*) FROM room_members WHERE room_id = :roomId AND user_id = :userId")
                .param("roomId", UUID.fromString(roomId))
                .param("userId", UUID.fromString(friend.userId()))
                .query(Integer.class)
                .single();
        int activeRows = jdbc.sql("""
                        SELECT count(*) FROM room_members
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                        """)
                .param("roomId", UUID.fromString(roomId))
                .param("userId", UUID.fromString(friend.userId()))
                .query(Integer.class)
                .single();
        assertThat(rows).isEqualTo(1);
        assertThat(activeRows).isEqualTo(1);
    }

    @Test
    void rejoinIsAlsoBlockedWhenTheRoomIsFull() throws Exception {
        Session owner = newUser("방장");
        Session leaver = newUser("나간 사람");
        Session newcomer = newUser("새 사람");
        String roomId = createRoom(owner, "작은 방");
        jdbc.sql("UPDATE rooms SET max_members = 2 WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        String code = createInvite(owner, roomId);
        post("/v1/invites/" + code + "/accept", leaver.accessToken(), null);
        post("/v1/rooms/" + roomId + "/leave", leaver.accessToken(), null);
        post("/v1/invites/" + code + "/accept", newcomer.accessToken(), null);

        assertError(post("/v1/invites/" + code + "/accept", leaver.accessToken(), null), 409, "ROOM_FULL");
    }
}
