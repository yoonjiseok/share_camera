package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoomMembershipTest extends IntegrationTest {

    @Test
    void creatorIsTheOnlyMemberOfANewRoom() throws Exception {
        Session owner = newUser("방장");

        Response created = post("/v1/rooms", owner.accessToken(), Map.of("name", "주말 모임"));

        assertThat(created.status()).isEqualTo(200);
        assertThat(created.body().get("name").asText()).isEqualTo("주말 모임");
        assertThat(created.body().get("memberCount").asInt()).isEqualTo(1);
        assertThat(created.body().get("maxMembers").asInt()).isEqualTo(10);
        assertThat(created.body().get("plan").asText()).isEqualTo("free");
        assertThat(created.body().get("openGatheringId").isNull()).isTrue();
        assertThat(created.body().get("createdAt").asText()).isNotBlank();

        String roomId = created.body().get("id").asText();
        Response detail = get("/v1/rooms/" + roomId, owner.accessToken());
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.body().get("memberPreview")).hasSize(1);
        assertThat(detail.body().get("memberPreview").get(0).get("userId").asText()).isEqualTo(owner.userId());
        assertThat(detail.body().get("memberPreview").get(0).get("nickname").asText()).isEqualTo("방장");
        assertThat(detail.body().get("openGathering").isNull()).isTrue();

        Response list = get("/v1/rooms", owner.accessToken());
        assertThat(list.body().get("rooms")).hasSize(1);
        assertThat(list.body().get("rooms").get(0).get("id").asText()).isEqualTo(roomId);
    }

    @Test
    void roomCreationRequiresAgeConfirmation() throws Exception {
        Session unconfirmed = login(uniqueProviderUserId());

        assertError(post("/v1/rooms", unconfirmed.accessToken(), Map.of("name", "방")), 403, "AGE_NOT_CONFIRMED");
    }

    @Test
    void roomNameIsValidated() throws Exception {
        Session owner = newUser("방장");

        assertError(post("/v1/rooms", owner.accessToken(), Map.of("name", "  ")), 400, "VALIDATION");
        assertError(post("/v1/rooms", owner.accessToken(), Map.of()), 400, "VALIDATION");
        assertError(post("/v1/rooms", owner.accessToken(), Map.of("name", "가".repeat(31))), 400, "VALIDATION");
    }

    @Test
    void nonMembersCannotAccessARoom() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        String token = outsider.accessToken();

        assertError(get("/v1/rooms/" + roomId, token), 403, "FORBIDDEN");
        assertError(patch("/v1/rooms/" + roomId, token, Map.of("name", "바꿈")), 403, "FORBIDDEN");
        assertError(post("/v1/rooms/" + roomId + "/leave", token, null), 403, "FORBIDDEN");
        assertError(post("/v1/rooms/" + roomId + "/invites", token, null), 403, "FORBIDDEN");
        assertError(post("/v1/rooms/" + roomId + "/gatherings", token, Map.of()), 403, "FORBIDDEN");
        assertError(get("/v1/rooms/" + roomId + "/gatherings", token), 403, "FORBIDDEN");
        assertThat(get("/v1/rooms", token).body().get("rooms")).isEmpty();

        // The room is untouched.
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("name").asText())
                .isEqualTo("우리 방");
    }

    @Test
    void unknownRoomIsNotFound() throws Exception {
        Session user = newUser("사용자");

        assertError(get("/v1/rooms/" + UUID.randomUUID(), user.accessToken()), 404, "NOT_FOUND");
    }

    @Test
    void membersCanRename() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "원래 이름");
        join(friend, roomId, owner);

        Response renamed = patch("/v1/rooms/" + roomId, friend.accessToken(), Map.of("name", "새 이름"));

        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.body().get("name").asText()).isEqualTo("새 이름");
        assertThat(renamed.body().get("memberCount").asInt()).isEqualTo(2);
    }

    @Test
    void leavingRemovesAccessButKeepsTheMembershipRow() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);

        assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status())
                .isEqualTo(204);

        assertError(get("/v1/rooms/" + roomId, friend.accessToken()), 403, "FORBIDDEN");
        assertThat(get("/v1/rooms", friend.accessToken()).body().get("rooms")).isEmpty();
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("memberCount").asInt())
                .isEqualTo(1);
        int leftRows = jdbc.sql("""
                        SELECT count(*) FROM room_members
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NOT NULL
                        """)
                .param("roomId", UUID.fromString(roomId))
                .param("userId", UUID.fromString(friend.userId()))
                .query(Integer.class)
                .single();
        assertThat(leftRows).isEqualTo(1);
    }
}
