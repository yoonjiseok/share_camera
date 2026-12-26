package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

/** The optional 6-digit password that brings a participant back (CLAUDE.md "비밀번호로 되찾기"). */
@TestPropertySource(properties = "app.rate-limit.recovery.max=100")
class PinTest extends IntegrationTest {

    private static final String PIN = "482915";
    private static final String WRONG = "000000";

    private record Room(Session owner, String id, String code) {}

    @Test
    void thePasswordGivenAtJoinBringsTheSameParticipantAndAllTheirRoomsBack() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        String second = createRoom(room.owner(), "둘째 방");
        join(guest, second, room.owner());

        assertThat(get("/v1/me", guest.accessToken()).body().get("hasPin").asBoolean()).isTrue();
        String stored = storedHash(guest.userId());
        assertThat(stored).startsWith("pbkdf2-sha256$1000$").doesNotContain(PIN);

        MockHttpServletResponse response = recover(room.code(), guest.userId(), PIN);
        Session back = session(response);
        JsonNode body = json(response);
        assertThat(back.userId()).isEqualTo(guest.userId());
        assertThat(body.get("room").get("id").asText()).isEqualTo(room.id());
        assertThat(body.has("refreshToken")).isFalse();
        assertThat(get("/v1/rooms", back.accessToken()).body().get("rooms").size()).isEqualTo(2);
        // Recovering does not disconnect the first browser.
        assertThat(refresh(guest.refreshToken()).getStatus()).isEqualTo(200);
        assertThat(session(refresh(back.refreshToken())).userId()).isEqualTo(guest.userId());
    }

    @Test
    void equalPasswordsAreStoredWithDifferentSaltsAndJoiningWithoutOneStoresNothing() throws Exception {
        Room room = room();
        Session first = joinWithPin(room.code(), "하객1", PIN);
        Session second = joinWithPin(room.code(), "하객2", PIN);
        Session without = session(joinRequest(room.code(), "하객3"));

        assertThat(storedHash(first.userId())).isNotEqualTo(storedHash(second.userId()));
        assertThat(storedHash(without.userId())).isNull();
        assertThat(get("/v1/me", without.accessToken()).body().get("hasPin").asBoolean()).isFalse();
    }

    @Test
    void onlyExactlySixAsciiDigitsAreAccepted() throws Exception {
        Room room = room();
        Session user = session(joinRequest(room.code(), "하객"));
        int before = userCount();

        for (String bad : new String[] {"", "12345", "1234567", "12345a", " 12345", "１２３４５６"}) {
            assertError(post("/v1/invites/" + room.code() + "/join", null, joinBody("새 하객", bad)), 400, "VALIDATION");
            assertError(put("/v1/me/pin", user.accessToken(), Map.of("pin", bad)), 400, "VALIDATION");
            assertError(asResponse(recover(room.code(), user.userId(), bad)), 400, "VALIDATION");
        }
        assertError(put("/v1/me/pin", user.accessToken(), Map.of()), 400, "VALIDATION");
        assertError(post("/v1/invites/" + room.code() + "/recover", null, Map.of("pin", PIN)), 400, "VALIDATION");
        assertError(put("/v1/me/pin", null, Map.of("pin", PIN)), 401, "UNAUTHORIZED");
        assertThat(userCount()).isEqualTo(before);
    }

    @Test
    void tooEasyPasswordsCannotBeSet() throws Exception {
        Room room = room();
        Session user = session(joinRequest(room.code(), "하객"));
        int before = userCount();

        for (String easy : new String[] {"000000", "777777", "123456", "012345", "654321", "987654"}) {
            assertError(post("/v1/invites/" + room.code() + "/join", null, joinBody("새 하객", easy)), 400, "VALIDATION");
            assertError(put("/v1/me/pin", user.accessToken(), Map.of("pin", easy)), 400, "VALIDATION");
        }
        assertThat(userCount()).isEqualTo(before);
        assertThat(put("/v1/me/pin", user.accessToken(), Map.of("pin", "112233")).status()).isEqualTo(204);
    }

    @Test
    void aParticipantLinkedToKakaoCannotSetAPassword() throws Exception {
        Room room = room();

        assertError(put("/v1/me/pin", room.owner().accessToken(), Map.of("pin", PIN)), 400, "VALIDATION");
        assertThat(storedHash(room.owner().userId())).isNull();
        // Removing is always allowed.
        assertThat(delete("/v1/me/pin", room.owner().accessToken(), null).status()).isEqualTo(204);
    }

    @Test
    void theListHasOnlyCurrentMembersWithAPasswordAndOnlyThreeFields() throws Exception {
        Room room = room();
        Session with = joinWithPin(room.code(), "비번 있음", PIN);
        session(joinRequest(room.code(), "비번 없음"));
        Session left = joinWithPin(room.code(), "나간 사람", PIN);
        assertThat(post("/v1/rooms/" + room.id() + "/leave", left.accessToken(), null).status())
                .isEqualTo(204);
        Room other = room();
        joinWithPin(other.code(), "다른 방", PIN);

        JsonNode members = get("/v1/invites/" + room.code() + "/members-with-pin", null)
                .body().get("members");

        assertThat(members.size()).isEqualTo(1);
        assertThat(members.get(0).get("id").asText()).isEqualTo(with.userId());
        assertThat(members.get(0).get("nickname").asText()).isEqualTo("비번 있음");
        assertThat(members.get(0).get("profileColor").asText()).isEqualTo("#3366FF");
        assertThat(members.get(0).size()).isEqualTo(3);
    }

    @Test
    void unknownExpiredAndReplacedInvitesGiveNothing() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);

        assertError(get("/v1/invites/NoSuchCode12/members-with-pin", null), 404, "NOT_FOUND");
        assertError(asResponse(recover("NoSuchCode12", guest.userId(), PIN)), 404, "NOT_FOUND");

        String newer = createInvite(room.owner(), room.id());
        assertError(get("/v1/invites/" + room.code() + "/members-with-pin", null), 410, "INVITE_INVALID");
        assertError(asResponse(recover(room.code(), guest.userId(), PIN)), 410, "INVITE_INVALID");

        jdbc.sql("UPDATE invites SET expires_at = now() - interval '1 second' WHERE code = :code")
                .param("code", newer)
                .update();
        assertError(get("/v1/invites/" + newer + "/members-with-pin", null), 410, "INVITE_INVALID");
        assertError(asResponse(recover(newer, guest.userId(), PIN)), 410, "INVITE_INVALID");
    }

    @Test
    void everyKindOfFailureAnswersTheSame() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        Session noPin = session(joinRequest(room.code(), "비번 없음"));
        Session stranger = joinWithPin(room().code(), "다른 방", PIN);
        Session left = joinWithPin(room.code(), "나간 사람", PIN);
        post("/v1/rooms/" + room.id() + "/leave", left.accessToken(), null);
        Session deleted = joinWithPin(room.code(), "탈퇴", PIN);
        jdbc.sql("UPDATE users SET status = 'deleted', deleted_at = now() WHERE id = :id")
                .param("id", UUID.fromString(deleted.userId()))
                .update();

        Response wrong = asResponse(recover(room.code(), guest.userId(), WRONG));
        assertError(wrong, 401, "UNAUTHORIZED");
        for (String userId : new String[] {
            UUID.randomUUID().toString(), noPin.userId(), stranger.userId(), left.userId(), deleted.userId()
        }) {
            MockHttpServletResponse response = recover(room.code(), userId, PIN);
            assertThat(asResponse(response)).isEqualTo(wrong);
            assertThat(response.getCookie(REFRESH_COOKIE)).isNull();
        }
        // Someone who is not offered in this room is not counted against either.
        for (int i = 0; i < 6; i++) {
            assertError(asResponse(recover(room.code(), stranger.userId(), WRONG)), 401, "UNAUTHORIZED");
        }
        assertThat(failedCount(stranger.userId())).isZero();
    }

    @Test
    void fiveWrongGuessesLockTheUserForTenMinutesEvenForTheRightPassword() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        Session other = joinWithPin(room.code(), "다른 하객", PIN);

        for (int i = 0; i < 5; i++) {
            assertError(asResponse(recover(room.code(), guest.userId(), WRONG)), 401, "UNAUTHORIZED");
        }
        Response locked = asResponse(recover(room.code(), guest.userId(), PIN));
        assertError(locked, 429, "RATE_LIMITED");
        assertThat(locked.body().get("message").asText()).contains("10분 뒤");
        // Only that user; and the browsers already in stay in.
        assertThat(recover(room.code(), other.userId(), PIN).getStatus()).isEqualTo(200);
        assertThat(refresh(guest.refreshToken()).getStatus()).isEqualTo(200);

        clock.set(clock.instant().plus(Duration.ofMinutes(9).plusSeconds(30)));
        Response still = asResponse(recover(room.code(), guest.userId(), PIN));
        assertError(still, 429, "RATE_LIMITED");
        assertThat(still.body().get("message").asText()).contains("1분 뒤");

        clock.set(clock.instant().plus(Duration.ofMinutes(1)));
        // A fresh set of tries after the lock.
        assertError(asResponse(recover(room.code(), guest.userId(), WRONG)), 401, "UNAUTHORIZED");
        assertThat(failedCount(guest.userId())).isEqualTo(1);
        assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
        assertThat(failedCount(guest.userId())).isZero();
    }

    @Test
    void aSuccessStartsTheCountAgain() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);

        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 4; i++) {
                assertError(asResponse(recover(room.code(), guest.userId(), WRONG)), 401, "UNAUTHORIZED");
            }
            assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
        }
    }

    @Test
    void parallelGuessesCannotExceedTheLimit() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        List<Integer> statuses = guessTogether(room, guest, 20);

        assertThat(statuses).filteredOn(status -> status == 401).hasSize(5);
        assertThat(statuses).filteredOn(status -> status == 429).hasSize(15);
        assertThat(failedCount(guest.userId())).isEqualTo(5);
    }

    @Test
    void tenWrongPasswordsWithinADayBlockUntilADayAfterTheFirst() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        Session other = joinWithPin(room.code(), "다른 하객", PIN);
        Instant first = clock.instant();

        guessWrong(room, guest, 5);
        clock.set(first.plus(Duration.ofMinutes(10)));
        guessWrong(room, guest, 5);

        // Also after the short lock is over, and even with the right password.
        clock.set(first.plus(Duration.ofMinutes(30)));
        MockHttpServletResponse response = recover(room.code(), guest.userId(), PIN);
        Response blocked = asResponse(response);
        assertError(blocked, 429, "RECOVERY_BLOCKED");
        assertThat(blocked.body().get("message").asText()).contains("내일");
        assertThat(response.getCookie(REFRESH_COOKIE)).isNull();
        assertThat(recover(room.code(), other.userId(), PIN).getStatus()).isEqualTo(200);

        clock.set(first.plus(Duration.ofHours(24)).minusSeconds(1));
        assertError(asResponse(recover(room.code(), guest.userId(), PIN)), 429, "RECOVERY_BLOCKED");
        clock.set(first.plus(Duration.ofHours(24)));
        assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
    }

    @Test
    void aSuccessDoesNotStartTheDaysCountAgain() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);

        for (int round = 0; round < 2; round++) {
            guessWrong(room, guest, 4);
            assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
        }
        guessWrong(room, guest, 2);

        assertError(asResponse(recover(room.code(), guest.userId(), PIN)), 429, "RECOVERY_BLOCKED");
    }

    @Test
    void theDaysCountStartsAgainADayAfterItsFirstFailure() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        Instant first = clock.instant();

        guessWrong(room, guest, 5);
        clock.set(first.plus(Duration.ofMinutes(10)));
        guessWrong(room, guest, 4);
        assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
        clock.set(first.plus(Duration.ofHours(25)));
        // The tenth wrong password ever, but the first of a new window.
        guessWrong(room, guest, 4);

        assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);
    }

    @Test
    void parallelGuessesCannotExceedTheDaysLimit() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        guessWrong(room, guest, 5);
        clock.set(clock.instant().plus(Duration.ofMinutes(10)));
        guessWrong(room, guest, 2);
        assertThat(recover(room.code(), guest.userId(), PIN).getStatus()).isEqualTo(200);

        // Seven of the day's ten are used; the short count is at zero again.
        List<Integer> statuses = guessTogether(room, guest, 20);

        assertThat(statuses).filteredOn(status -> status == 401).hasSize(3);
        assertThat(statuses).filteredOn(status -> status == 429).hasSize(17);
    }

    @Test
    void aNewPasswordEndsTheDaysBlock() throws Exception {
        Room room = room();
        Session guest = joinWithPin(room.code(), "하객", PIN);
        guessWrong(room, guest, 5);
        clock.set(clock.instant().plus(Duration.ofMinutes(10)));
        guessWrong(room, guest, 5);

        assertThat(put("/v1/me/pin", guest.accessToken(), Map.of("pin", "111222")).status())
                .isEqualTo(204);

        assertThat(recover(room.code(), guest.userId(), "111222").getStatus()).isEqualTo(200);
    }

    @Test
    void settingTheFirstPasswordKeepsOtherBrowsersAndChangingItDisconnectsThem() throws Exception {
        Room room = room();
        Session first = session(joinRequest(room.code(), "하객"));
        assertThat(put("/v1/me/pin", first.accessToken(), Map.of("pin", PIN)).status()).isEqualTo(204);
        Session second = session(recover(room.code(), first.userId(), PIN));
        // The calling browser refreshed in the meantime: an older access token of it still counts as it.
        Session secondRefreshed = session(refresh(second.refreshToken()));
        Session third = session(recover(room.code(), first.userId(), PIN));
        assertThat(refresh(first.refreshToken()).getStatus()).isEqualTo(200);
        for (int i = 0; i < 5; i++) {
            recover(room.code(), first.userId(), WRONG);
        }

        assertThat(put("/v1/me/pin", second.accessToken(), Map.of("pin", "111222")).status())
                .isEqualTo(204);

        assertError(asResponse(refresh(third.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(refresh(secondRefreshed.refreshToken()).getStatus()).isEqualTo(200);
        // The lock is gone with the old password, and only the new one works.
        assertThat(failedCount(first.userId())).isZero();
        assertError(asResponse(recover(room.code(), first.userId(), PIN)), 401, "UNAUTHORIZED");
        assertThat(recover(room.code(), first.userId(), "111222").getStatus()).isEqualTo(200);
    }

    @Test
    void removingThePasswordDisconnectsOtherBrowsersAndEndsRecovery() throws Exception {
        Room room = room();
        Session mine = joinWithPin(room.code(), "하객", PIN);
        Session other = session(recover(room.code(), mine.userId(), PIN));
        recover(room.code(), mine.userId(), WRONG);

        assertThat(delete("/v1/me/pin", mine.accessToken(), null).status()).isEqualTo(204);

        assertThat(storedHash(mine.userId())).isNull();
        assertThat(failedCount(mine.userId())).isZero();
        assertThat(get("/v1/me", mine.accessToken()).body().get("hasPin").asBoolean()).isFalse();
        assertError(asResponse(refresh(other.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(refresh(mine.refreshToken()).getStatus()).isEqualTo(200);
        assertError(asResponse(recover(room.code(), mine.userId(), PIN)), 401, "UNAUTHORIZED");
        // Nothing left to remove.
        assertThat(delete("/v1/me/pin", mine.accessToken(), null).status()).isEqualTo(204);
    }

    @Test
    void theRecoveryLinkIsGone() throws Exception {
        Session user = newUser("방장");

        assertError(post("/v1/me/recovery-link", user.accessToken(), null), 404, "NOT_FOUND");
        assertThat(get("/v1/me", user.accessToken()).body().has("hasRecoveryLink")).isFalse();
    }

    private void guessWrong(Room room, Session guest, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            assertError(asResponse(recover(room.code(), guest.userId(), WRONG)), 401, "UNAUTHORIZED");
        }
    }

    /** Statuses of wrong guesses sent at the same moment. */
    private List<Integer> guessTogether(Room room, Session guest, int guesses) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(guesses);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < guesses; i++) {
                calls.add(() -> {
                    go.await();
                    return recover(room.code(), guest.userId(), WRONG).getStatus();
                });
            }
            List<Future<Integer>> results = calls.stream().map(pool::submit).toList();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    private Room room() throws Exception {
        Session owner = newUser("방장");
        String id = createRoom(owner, "우리 방");
        return new Room(owner, id, createInvite(owner, id));
    }

    private static Map<String, Object> joinBody(String nickname, String pin) {
        Map<String, Object> body = new HashMap<>();
        body.put("nickname", nickname);
        body.put("profileColor", "#3366FF");
        body.put("ageConfirmed", true);
        body.put("pin", pin);
        return body;
    }

    private Session joinWithPin(String code, String nickname, String pin) throws Exception {
        return session(exchange(
                HttpMethod.POST, "/v1/invites/" + code + "/join", joinBody(nickname, pin), Map.of(), null));
    }

    private MockHttpServletResponse recover(String code, String userId, String pin) throws Exception {
        return exchange(
                HttpMethod.POST,
                "/v1/invites/" + code + "/recover",
                Map.of("userId", userId, "pin", pin),
                Map.of(),
                null);
    }

    private String storedHash(String userId) {
        return jdbc.sql("SELECT pin_hash FROM users WHERE id = :id")
                .param("id", UUID.fromString(userId))
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getString(1)))
                .single()
                .orElse(null);
    }

    private int failedCount(String userId) {
        return jdbc.sql("SELECT pin_failed_count FROM users WHERE id = :id")
                .param("id", UUID.fromString(userId))
                .query(Integer.class)
                .single();
    }

    private int userCount() {
        return jdbc.sql("SELECT count(*) FROM users").query(Integer.class).single();
    }
}
