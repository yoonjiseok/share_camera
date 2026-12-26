package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.photo.DailyPhotoJobs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Who may do what, input limits and housekeeping. */
class HardeningRulesTest extends HardeningSupport {

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Test
    void onlyTheCreatorReplacesTheLinkOrRenamesAPrepaidRoom() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("하객");
        String roomId = createRoom(owner, "결혼식");
        join(friend, roomId, owner);
        // Free rooms: any member.
        assertThat(post("/v1/rooms/" + roomId + "/invites", friend.accessToken(), null).status())
                .isEqualTo(200);
        assertThat(patch("/v1/rooms/" + roomId, friend.accessToken(), Map.of("name", "바꿈")).status())
                .isEqualTo(200);
        prepay(roomId, "small", seoulDay(0));

        assertError(post("/v1/rooms/" + roomId + "/invites", friend.accessToken(), null), 403, "FORBIDDEN");
        assertError(patch("/v1/rooms/" + roomId, friend.accessToken(), Map.of("name", "장난")), 403, "FORBIDDEN");

        // The link can still be read and shared by everyone.
        assertThat(get("/v1/rooms/" + roomId + "/invite", friend.accessToken()).status())
                .isEqualTo(200);
        assertThat(post("/v1/rooms/" + roomId + "/invites", owner.accessToken(), null).status())
                .isEqualTo(200);
        assertThat(patch("/v1/rooms/" + roomId, owner.accessToken(), Map.of("name", "본식")).status())
                .isEqualTo(200);
    }

    @Test
    void acceptingAnInviteNeedsTheAgeConfirmation() throws Exception {
        Session owner = newUser("방장");
        Session unconfirmed = login(uniqueProviderUserId());
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);

        assertError(post("/v1/invites/" + code + "/accept", unconfirmed.accessToken(), null), 403, "AGE_NOT_CONFIRMED");

        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("memberCount").asInt())
                .isEqualTo(1);
    }

    @Test
    void anOversizedRequestBodyIsRefused() throws Exception {
        Session user = newUser("사용자");
        Map<String, Object> huge = Map.of("nickname", "가".repeat(70_000));

        assertError(patch("/v1/me", user.accessToken(), huge), 413, "VALIDATION");
        assertError(post("/v1/invites/nosuchcode/join", null, huge), 413, "VALIDATION");
    }

    @Test
    void anInvalidLinkTellsNothingAboutTheRoom() throws Exception {
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "비밀 방"));
        createInvite(owner, jdbc.sql("SELECT room_id::text FROM invites WHERE code = :code")
                .param("code", code)
                .query(String.class)
                .single());

        Response preview = get("/v1/invites/" + code, null);

        assertThat(preview.body().get("valid").asBoolean()).isFalse();
        assertThat(preview.body().path("roomName").isNull()).isTrue();
        assertThat(preview.body().path("memberCount").isNull()).isTrue();
    }

    @Test
    void blockingNeedsASharedRoomNowOrBefore() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session stranger = newUser("남");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null);

        assertError(put("/v1/blocks/" + stranger.userId(), owner.accessToken(), null), 404, "NOT_FOUND");
        assertThat(put("/v1/blocks/" + friend.userId(), owner.accessToken(), null).status())
                .isEqualTo(204);
    }

    @Test
    void namesWithControlCharactersAreRefused() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        for (String bad : new String[] {"a\u0000b", "a\nb", "a\u007fb"}) {
            assertError(patch("/v1/me", owner.accessToken(), Map.of("nickname", bad)), 400, "VALIDATION");
            assertError(post("/v1/rooms", owner.accessToken(), Map.of("name", bad)), 400, "VALIDATION");
            assertError(patch("/v1/rooms/" + roomId, owner.accessToken(), Map.of("name", bad)), 400, "VALIDATION");
            assertError(
                    post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", bad)),
                    400,
                    "VALIDATION");
        }
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        assertError(
                post("/v1/reports", owner.accessToken(), Map.of("photoId", photoId, "reason", "a\u0000b")),
                400,
                "VALIDATION");
        // A reason may have several lines.
        assertThat(post("/v1/reports", owner.accessToken(), Map.of("photoId", photoId, "reason", "a\nb"))
                        .status())
                .isEqualTo(204);
    }

    @Test
    void theDeploymentCannotBeSwitchedToTheLocalProfileByItsEnvFile() throws Exception {
        assertThat(Files.readString(Path.of("deploy/compose.yaml"))).contains("SPRING_PROFILES_ACTIVE: \"\"");
    }

    @Test
    void oldTokensAndDoneDeletionsArePurged() throws Exception {
        Session user = newUser("사용자");
        String key = "test/" + user.userId();
        jdbc.sql("""
                        INSERT INTO refresh_tokens (id, user_id, session_id, token_hash, expires_at, revoked_at, created_at)
                        SELECT gen_random_uuid(), :id, gen_random_uuid(), :id || v.tag, now() + v.expires,
                               now() + v.revoked, now() - interval '90 days'
                          FROM (VALUES ('expired', interval '-40 days', NULL::interval),
                                       ('revoked', interval '90 days', interval '-40 days'),
                                       ('fresh', interval '90 days', interval '-1 day')) v(tag, expires, revoked)
                        """)
                .param("id", uuid(user.userId()))
                .update();
        jdbc.sql("""
                        INSERT INTO storage_deletions (id, object_key, reason, due_at, done_at, created_at)
                        SELECT gen_random_uuid(), :key || v.tag, 'test', now() + interval '1 day', now() + v.done, now()
                          FROM (VALUES ('old', interval '-40 days'), ('new', interval '-1 day'),
                                       ('open', NULL::interval)) v(tag, done)
                        """)
                .param("key", key)
                .update();

        dailyJobs.run();

        // The one left besides 'fresh' is the live session.
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = :id")
                        .param("id", uuid(user.userId()))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        assertThat(jdbc.sql("SELECT object_key FROM storage_deletions WHERE object_key LIKE :key || '%'")
                        .param("key", key)
                        .query(String.class)
                        .list())
                .containsExactlyInAnyOrder(key + "new", key + "open");
    }
}
