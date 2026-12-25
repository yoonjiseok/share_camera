package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sharecamera.common.UuidV7;
import com.sharecamera.gathering.GatheringService;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

class GatheringTest extends IntegrationTest {

    @Autowired
    GatheringService gatheringService;

    @Test
    void startOpensAGatheringVisibleOnTheRoom() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        Response started = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "성수 브런치"));

        assertThat(started.status()).isEqualTo(200);
        String gatheringId = started.body().get("id").asText();
        assertThat(started.body().get("roomId").asText()).isEqualTo(roomId);
        assertThat(started.body().get("name").asText()).isEqualTo("성수 브런치");
        assertThat(started.body().get("status").asText()).isEqualTo("open");
        assertThat(started.body().get("startedAt").asText()).isNotBlank();
        assertThat(started.body().get("endedAt").isNull()).isTrue();
        assertThat(started.body().get("photoCount").asInt()).isZero();

        Response detail = get("/v1/rooms/" + roomId, owner.accessToken());
        assertThat(detail.body().get("openGatheringId").asText()).isEqualTo(gatheringId);
        assertThat(detail.body().get("openGathering").get("id").asText()).isEqualTo(gatheringId);
    }

    @Test
    void startWithoutBodyOrNameGetsADefaultName() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        Response started = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), null);

        assertThat(started.status()).isEqualTo(200);
        assertThat(started.body().get("name").asText()).endsWith("모임");
    }

    @Test
    void onlyOneGatheringCanBeOpenPerRoom() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String otherRoomId = createRoom(owner, "다른 방");

        assertThat(post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of()).status())
                .isEqualTo(200);
        assertError(
                post("/v1/rooms/" + roomId + "/gatherings", friend.accessToken(), Map.of()),
                409,
                "GATHERING_ALREADY_OPEN");

        // Another room is independent.
        assertThat(post("/v1/rooms/" + otherRoomId + "/gatherings", owner.accessToken(), Map.of()).status())
                .isEqualTo(200);
        assertThat(get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken()).body().get("gatherings"))
                .hasSize(1);
    }

    @Test
    void databaseItselfRejectsASecondOpenGathering() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of());

        // Bypasses the service check: the partial unique index is the last line of defense.
        assertThatThrownBy(() -> jdbc.sql("""
                                INSERT INTO gatherings (id, room_id, name, status, started_at)
                                VALUES (:id, :roomId, 'second', 'open', now())
                                """)
                        .param("id", UuidV7.generate())
                        .param("roomId", UUID.fromString(roomId))
                        .update())
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void databaseRejectsUnknownStatus() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        assertThatThrownBy(() -> jdbc.sql("""
                                INSERT INTO gatherings (id, room_id, name, status, started_at)
                                VALUES (:id, :roomId, 'bad', 'paused', now())
                                """)
                        .param("id", UuidV7.generate())
                        .param("roomId", UUID.fromString(roomId))
                        .update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void endClosesTheGatheringAndANewOneCanStart() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String firstId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "첫 모임"))
                .body()
                .get("id")
                .asText();

        // Any member can end it, not only the one who started it.
        Response ended = post("/v1/gatherings/" + firstId + "/end", friend.accessToken(), null);
        assertThat(ended.status()).isEqualTo(200);
        assertThat(ended.body().get("status").asText()).isEqualTo("closed");
        String endedAt = ended.body().get("endedAt").asText();
        assertThat(endedAt).isNotBlank();

        // Ending again changes nothing.
        Response endedAgain = post("/v1/gatherings/" + firstId + "/end", owner.accessToken(), null);
        assertThat(endedAgain.status()).isEqualTo(200);
        assertThat(endedAgain.body().get("endedAt").asText()).isEqualTo(endedAt);

        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("openGatheringId").isNull())
                .isTrue();

        Response second = post("/v1/rooms/" + roomId + "/gatherings", friend.accessToken(), Map.of("name", "둘째 모임"));
        assertThat(second.status()).isEqualTo(200);

        // Newest first.
        Response list = get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken());
        assertThat(list.body().get("gatherings")).hasSize(2);
        assertThat(list.body().get("gatherings").get(0).get("name").asText()).isEqualTo("둘째 모임");
        assertThat(list.body().get("gatherings").get(1).get("name").asText()).isEqualTo("첫 모임");
    }

    @Test
    void onlyTheFirstGatheringOfARoomIsLimitExempt() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String firstId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of())
                .body()
                .get("id")
                .asText();
        post("/v1/gatherings/" + firstId + "/end", owner.accessToken(), null);
        String secondId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of())
                .body()
                .get("id")
                .asText();

        assertThat(limitExempt(firstId)).isTrue();
        assertThat(limitExempt(secondId)).isFalse();
    }

    @Test
    void startRequiresAgeConfirmation() throws Exception {
        Session owner = newUser("방장");
        Session unconfirmed = login("kakao", uniqueProviderUserId());
        String roomId = createRoom(owner, "우리 방");
        join(unconfirmed, roomId, owner);

        assertError(
                post("/v1/rooms/" + roomId + "/gatherings", unconfirmed.accessToken(), Map.of()),
                403,
                "AGE_NOT_CONFIRMED");
    }

    @Test
    void nonMembersCannotEndAGathering() throws Exception {
        Session owner = newUser("방장");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of())
                .body()
                .get("id")
                .asText();

        assertError(post("/v1/gatherings/" + gatheringId + "/end", outsider.accessToken(), null), 403, "FORBIDDEN");
        assertError(
                post("/v1/gatherings/" + UUID.randomUUID() + "/end", outsider.accessToken(), null), 404, "NOT_FOUND");
        assertThat(status(gatheringId)).isEqualTo("open");
    }

    @Test
    void autoCloseUsesLastPhotoOrStartTime() throws Exception {
        Session owner = newUser("방장");
        String idleNoPhoto = startGatheringInNewRoom(owner);
        String idleOldPhoto = startGatheringInNewRoom(owner);
        String oldStartRecentPhoto = startGatheringInNewRoom(owner);
        String justStarted = startGatheringInNewRoom(owner);
        String almostDue = startGatheringInNewRoom(owner);

        // Configured auto-close duration is 3 hours.
        setTimes(idleNoPhoto, "181 minutes", null);
        setTimes(idleOldPhoto, "10 hours", "181 minutes");
        setTimes(oldStartRecentPhoto, "10 hours", "1 hour");
        setTimes(almostDue, "179 minutes", null);

        int closed = gatheringService.closeInactive(Instant.now());

        assertThat(closed).isGreaterThanOrEqualTo(2);
        assertThat(status(idleNoPhoto)).isEqualTo("closed");
        assertThat(status(idleOldPhoto)).isEqualTo("closed");
        assertThat(status(oldStartRecentPhoto)).isEqualTo("open");
        assertThat(status(justStarted)).isEqualTo("open");
        assertThat(status(almostDue)).isEqualTo("open");

        int closedWithEndTime = jdbc.sql("SELECT count(*) FROM gatherings WHERE id = :id AND ended_at IS NOT NULL")
                .param("id", UUID.fromString(idleNoPhoto))
                .query(Integer.class)
                .single();
        assertThat(closedWithEndTime).isEqualTo(1);
    }

    private String startGatheringInNewRoom(Session owner) throws Exception {
        String roomId = createRoom(owner, "자동 종료 방");
        Response started = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of());
        assertThat(started.status()).isEqualTo(200);
        return started.body().get("id").asText();
    }

    /** Moves a gathering's start (and optionally last photo) into the past. Intervals are test constants. */
    private void setTimes(String gatheringId, String startedAgo, String lastPhotoAgo) {
        String lastPhoto = lastPhotoAgo == null ? "NULL" : "now() - interval '" + lastPhotoAgo + "'";
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '" + startedAgo + "', last_photo_at = "
                        + lastPhoto + " WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private String status(String gatheringId) {
        return jdbc.sql("SELECT status FROM gatherings WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .query(String.class)
                .single();
    }

    private boolean limitExempt(String gatheringId) {
        return jdbc.sql("SELECT limit_exempt FROM gatherings WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .query(Boolean.class)
                .single();
    }
}
