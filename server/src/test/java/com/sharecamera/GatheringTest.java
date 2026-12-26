package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sharecamera.common.UuidV7;
import com.sharecamera.gathering.GatheringService;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

class GatheringTest extends HardeningSupport {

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
    void gatheringsAreNumberedInStartOrderWithinTheirRoom() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String otherRoomId = createRoom(owner, "다른 방");

        Response first = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "첫 모임"));
        String firstId = first.body().get("id").asText();
        assertThat(first.body().get("number").asInt()).isEqualTo(1);
        Response ended = post("/v1/gatherings/" + firstId + "/end", owner.accessToken(), null);
        assertThat(ended.body().get("number").asInt()).isEqualTo(1);
        aDayPasses(roomId);

        // Another room counts on its own.
        Response elsewhere = post("/v1/rooms/" + otherRoomId + "/gatherings", owner.accessToken(), Map.of());
        assertThat(elsewhere.body().get("number").asInt()).isEqualTo(1);

        Response second = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "둘째 모임"));
        String secondId = second.body().get("id").asText();
        assertThat(second.body().get("number").asInt()).isEqualTo(2);
        post("/v1/gatherings/" + secondId + "/end", owner.accessToken(), null);
        aDayPasses(roomId);
        Response third = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "셋째 모임"));
        assertThat(third.body().get("number").asInt()).isEqualTo(3);

        // Every place a gathering is returned carries the same number.
        Response list = get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken());
        assertThat(list.body().get("gatherings")).hasSize(3);
        assertThat(list.body().get("gatherings").get(0).get("number").asInt()).isEqualTo(3);
        assertThat(list.body().get("gatherings").get(1).get("number").asInt()).isEqualTo(2);
        assertThat(list.body().get("gatherings").get(2).get("number").asInt()).isEqualTo(1);
        assertThat(get("/v1/gatherings/" + secondId, owner.accessToken()).body().get("number").asInt())
                .isEqualTo(2);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken())
                        .body()
                        .get("openGathering")
                        .get("number")
                        .asInt())
                .isEqualTo(3);
        assertThat(get("/v1/rooms/" + otherRoomId + "/gatherings", owner.accessToken())
                        .body()
                        .get("gatherings")
                        .get(0)
                        .get("number")
                        .asInt())
                .isEqualTo(1);
    }

    @Test
    void numberFollowsStartTimeNotInsertOrder() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String firstId = startAndEnd(owner, roomId, Map.of());
        aDayPasses(roomId);
        String secondId = startAndEnd(owner, roomId, Map.of());
        // The gathering created second now started before the other one.
        setTimes(secondId, "2 days", null);

        assertThat(get("/v1/gatherings/" + secondId, owner.accessToken()).body().get("number").asInt())
                .isEqualTo(1);
        assertThat(get("/v1/gatherings/" + firstId, owner.accessToken()).body().get("number").asInt())
                .isEqualTo(2);
    }

    @Test
    void defaultNameIsThePlaceInTheRoom() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String otherRoomId = createRoom(owner, "다른 방");
        startAndEnd(owner, otherRoomId, Map.of());

        Response first = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of());
        post("/v1/gatherings/" + first.body().get("id").asText() + "/end", owner.accessToken(), null);
        aDayPasses(roomId);
        Response second = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", " "));
        post("/v1/gatherings/" + second.body().get("id").asText() + "/end", owner.accessToken(), null);
        aDayPasses(roomId);
        // A name the user gave is used as is, and still counts as one of the room's gatherings.
        Response named = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of("name", "성수 브런치"));
        post("/v1/gatherings/" + named.body().get("id").asText() + "/end", owner.accessToken(), null);
        aDayPasses(roomId);
        Response fourth = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), null);

        assertThat(first.body().get("name").asText()).isEqualTo("1번째 모임");
        assertThat(second.body().get("name").asText()).isEqualTo("2번째 모임");
        assertThat(named.body().get("name").asText()).isEqualTo("성수 브런치");
        assertThat(fourth.body().get("name").asText()).isEqualTo("4번째 모임");
        assertThat(fourth.body().get("number").asInt()).isEqualTo(4);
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

        aDayPasses(roomId);
        Response second = post("/v1/rooms/" + roomId + "/gatherings", friend.accessToken(), Map.of("name", "둘째 모임"));
        assertThat(second.status()).isEqualTo(200);

        // Newest first.
        Response list = get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken());
        assertThat(list.body().get("gatherings")).hasSize(2);
        assertThat(list.body().get("gatherings").get(0).get("name").asText()).isEqualTo("둘째 모임");
        assertThat(list.body().get("gatherings").get(1).get("name").asText()).isEqualTo("첫 모임");
    }

    @Test
    void noNewGatheringIsLimitExemptNotEvenTheFirst() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String firstId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of())
                .body()
                .get("id")
                .asText();
        post("/v1/gatherings/" + firstId + "/end", owner.accessToken(), null);
        aDayPasses(roomId);
        String secondId = post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of())
                .body()
                .get("id")
                .asText();

        assertThat(limitExempt(firstId)).isFalse();
        assertThat(limitExempt(secondId)).isFalse();
    }

    @Test
    void startRequiresAgeConfirmation() throws Exception {
        Session owner = newUser("방장");
        Session unconfirmed = login(uniqueProviderUserId());
        String roomId = createRoom(owner, "우리 방");
        seedMember(roomId, unconfirmed);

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

    @Test
    void aFreeRoomStartsOneGatheringADay() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        assertStartState(owner, roomId, true, null);
        String firstId = startGathering(owner, roomId);
        assertStartState(owner, roomId, false, "GATHERING_ALREADY_OPEN");
        assertError(start(friend, roomId), 409, "GATHERING_ALREADY_OPEN");

        endGathering(owner, firstId);

        Response refused = start(friend, roomId);
        assertError(refused, 409, "FREE_ROOM_DAILY_LIMIT");
        assertThat(refused.body().get("message").asText()).isEqualTo("무료 방은 하루에 모임을 한 번만 시작할 수 있어요");
        assertThat(get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken()).body().get("gatherings"))
                .hasSize(1);
        JsonNode room = assertStartState(owner, roomId, false, "FREE_ROOM_DAILY_LIMIT");
        assertThat(Instant.parse(room.get("nextGatheringStartAt").asText()))
                .isEqualTo(LocalDate.now(TestClock.SEOUL).plusDays(1).atStartOfDay(TestClock.SEOUL).toInstant());
        // Every room has its own day.
        assertThat(start(owner, createRoom(owner, "다른 방")).status()).isEqualTo(200);
    }

    @Test
    void theDayIsTheKoreanCalendarDay() throws Exception {
        Session owner = newUser("방장");
        String before = createRoom(owner, "자정 전");
        String after = createRoom(owner, "자정 뒤");
        endGathering(owner, startGathering(owner, before));
        endGathering(owner, startGathering(owner, after));
        // Half past midnight in Seoul; in UTC still the day before.
        clock.set(Instant.parse("2030-03-09T15:30:00Z"));
        startedAt(before, "2030-03-09T14:59:59Z");
        startedAt(after, "2030-03-09T15:00:00Z");

        assertThat(start(owner, before).status()).isEqualTo(200);
        assertError(start(owner, after), 409, "FREE_ROOM_DAILY_LIMIT");
    }

    @Test
    void subscribedRoomsStartAsOftenAsTheyLikeAndTheRuleReturnsWithTheFreePlan() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        subscribe(roomId);
        for (int i = 0; i < 3; i++) {
            endGathering(owner, startGathering(owner, roomId));
            assertStartState(owner, roomId, true, null);
        }

        expireSubscription(roomId);

        // Today's gatherings count, whatever the room was then.
        assertError(start(owner, roomId), 409, "FREE_ROOM_DAILY_LIMIT");
        aDayPasses(roomId);
        endGathering(owner, startGathering(owner, roomId));
        assertError(start(owner, roomId), 409, "FREE_ROOM_DAILY_LIMIT");
    }

    @Test
    void aPrepaidRoomSaysThatNothingCanBeStarted() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(5));

        JsonNode room = assertStartState(owner, roomId, false, "PREPAID_GATHERING_FIXED");
        assertThat(room.get("nextGatheringStartAt").isNull()).isTrue();
    }

    @Test
    void theDaysStartIsJudgedUnderTheRoomLock() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        // Another start that came and went while this one waited for the room.
        Response started = whileLocked(
                "SELECT id FROM rooms WHERE id = :id FOR UPDATE",
                uuid(roomId),
                () -> start(owner, roomId),
                () -> jdbc.sql("""
                                INSERT INTO gatherings (id, room_id, name, status, started_at, ended_at)
                                VALUES (:id, :roomId, '1번째 모임', 'closed', now(), now())
                                """)
                        .param("id", UuidV7.generate())
                        .param("roomId", uuid(roomId))
                        .update());

        assertError(started, 409, "FREE_ROOM_DAILY_LIMIT");
    }

    @Test
    void ofTwoStartsAtOnceOnlyOneHappens() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Callable<Integer> call = () -> {
                go.await();
                return start(owner, roomId).status();
            };
            Future<Integer> first = pool.submit(call);
            Future<Integer> second = pool.submit(call);
            go.countDown();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
    }

    private Response start(Session user, String roomId) throws Exception {
        return post("/v1/rooms/" + roomId + "/gatherings", user.accessToken(), Map.of());
    }

    private JsonNode assertStartState(Session user, String roomId, boolean canStart, String block)
            throws Exception {
        JsonNode room = get("/v1/rooms/" + roomId, user.accessToken()).body();
        assertThat(room.get("canStartGathering").asBoolean()).isEqualTo(canStart);
        assertThat(room.get("gatheringStartBlock").asText(null)).isEqualTo(block);
        return room;
    }

    private void startedAt(String roomId, String instant) {
        jdbc.sql("UPDATE gatherings SET started_at = CAST(:at AS timestamptz) WHERE room_id = :roomId")
                .param("at", instant)
                .param("roomId", uuid(roomId))
                .update();
    }

    private String startAndEnd(Session user, String roomId, Map<String, Object> body) throws Exception {
        Response started = post("/v1/rooms/" + roomId + "/gatherings", user.accessToken(), body);
        assertThat(started.status()).isEqualTo(200);
        String id = started.body().get("id").asText();
        assertThat(post("/v1/gatherings/" + id + "/end", user.accessToken(), null).status())
                .isEqualTo(200);
        return id;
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
