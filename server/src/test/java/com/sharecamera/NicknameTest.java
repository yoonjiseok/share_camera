package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/** Current members of one room may not share a nickname (CLAUDE.md "닉네임"). */
class NicknameTest extends HardeningSupport {

    private static final String LOCK_ROOM = "SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE";

    private record Room(Session owner, String id, String code) {}

    private Room room() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        return new Room(owner, roomId, createInvite(owner, roomId));
    }

    // ---- join

    @Test
    void joiningWithATakenNameIsRefusedAndNothingIsCreated() throws Exception {
        Room room = room();
        int users = count("users");

        MockHttpServletResponse response = joinRequest(room.code(), "방장");

        assertError(asResponse(response), 409, "NICKNAME_TAKEN");
        assertThat(json(response).get("message").asText()).isEqualTo("이 방에서 이미 쓰는 이름이에요. 다른 이름을 넣어 주세요.");
        assertThat(response.getCookie(REFRESH_COOKIE)).isNull();
        assertThat(count("users")).isEqualTo(users);
        assertThat(currentMembers(room.id())).isEqualTo(1);
    }

    @Test
    void namesAreComparedIgnoringCaseSpacingAndUnicodeForm() throws Exception {
        Room room = room();
        session(joinRequest(room.code(), "Kim Min"));
        session(joinRequest(room.code(), "\uAC00\uB098")); // "가나", composed

        for (String same : new String[] {
            "kim min",
            "KIM MIN",
            "  Kim Min  ",
            "Kim    Min",
            "Kim\u00A0Min",
            "Kim\u3000 Min",
            "\u00A0Kim Min",
            "\u1100\u1161\u1102\u1161" // "가나", decomposed
        }) {
            assertError(asResponse(joinRequest(room.code(), same)), 409, "NICKNAME_TAKEN");
        }
        assertThat(joinRequest(room.code(), "KimMin").getStatus()).isEqualTo(200);
    }

    @Test
    void invisibleCharactersAreRefused() throws Exception {
        Room room = room();
        int users = count("users");

        for (String hidden : new String[] {
            "방\u200B장", // zero-width space
            "방\u200C장",
            "방\u200D장", // zero-width joiner
            "방장\u2060",
            "\uFEFF방장",
            "\u202E방장",
            "방장\u00AD",
            "방장\u3164", // Hangul filler
            "\u115F방장",
            "방\u1160장",
            "방장\uFFA0",
            "방장\uDB40\uDC41", // a tag character
            "\u3164",
            "\u200B",
            "\u3164 \u3164"
        }) {
            assertError(asResponse(joinRequest(room.code(), hidden)), 400, "VALIDATION");
            assertError(patch("/v1/me", room.owner().accessToken(), Map.of("nickname", hidden)), 400, "VALIDATION");
            assertError(post("/v1/rooms", room.owner().accessToken(), Map.of("name", hidden)), 400, "VALIDATION");
        }
        assertThat(count("users")).isEqualTo(users);
        // Ordinary emoji and Hangul letters on their own are fine.
        assertThat(joinRequest(room.code(), "\u3131\uD83D\uDE00").getStatus()).isEqualTo(200);
    }

    @Test
    void theNameIsStoredTrimmedWithSingleSpaces() throws Exception {
        Room room = room();

        Session guest = session(joinRequest(room.code(), " \u3000Lee \u00A0  Ann "));

        assertThat(nickname(guest)).isEqualTo("Lee Ann");
        // Twenty characters once the run of spaces is one; a name of only spaces is none.
        assertThat(joinRequest(room.code(), "a".repeat(10) + "     " + "b".repeat(9)).getStatus()).isEqualTo(200);
        assertError(asResponse(joinRequest(room.code(), "\u00A0\u00A0")), 400, "VALIDATION");
    }

    @Test
    void theSameNameIsFineInAnotherRoom() throws Exception {
        Room first = room();
        Room second = room();
        session(joinRequest(first.code(), "지수"));

        assertThat(joinRequest(second.code(), "지수").getStatus()).isEqualTo(200);
    }

    @Test
    void theNameOfSomeoneWhoLeftOrWasKickedIsFree() throws Exception {
        Room room = room();
        Session leaver = session(joinRequest(room.code(), "떠난 사람"));
        Session kicked = session(joinRequest(room.code(), "내보낸 사람"));
        post("/v1/rooms/" + room.id() + "/leave", leaver.accessToken(), null);
        post("/v1/rooms/" + room.id() + "/members/" + kicked.userId() + "/kick", room.owner().accessToken(), null);

        assertThat(joinRequest(room.code(), "떠난 사람").getStatus()).isEqualTo(200);
        assertThat(joinRequest(room.code(), "내보낸 사람").getStatus()).isEqualTo(200);
    }

    @Test
    void aFullRoomAnswersThatBeforeAnythingAboutTheName() throws Exception {
        Room room = room();
        seedMembers(room.id(), 5);

        assertError(asResponse(joinRequest(room.code(), "방장")), 409, "ROOM_FULL");
    }

    // ---- accept

    @Test
    void enteringAnotherRoomWithATakenNameIsRefusedUntilTheNameChanges() throws Exception {
        Room home = room();
        Room other = room();
        session(joinRequest(other.code(), "민지"));
        Session me = session(joinRequest(home.code(), "민지"));

        assertError(accept(other, me), 409, "NICKNAME_TAKEN");
        assertThat(currentMembers(other.id())).isEqualTo(2);

        assertThat(rename(me, "민지2").status()).isEqualTo(200);
        assertThat(accept(other, me).status()).isEqualTo(200);
        assertThat(previewNames(home)).contains("민지2").doesNotContain("민지");
    }

    @Test
    void comingBackAfterLeavingOrAnUndoneKickChecksTheName() throws Exception {
        Room room = room();
        Session leaver = session(joinRequest(room.code(), "하나"));
        Session kicked = session(joinRequest(room.code(), "두리"));
        post("/v1/rooms/" + room.id() + "/leave", leaver.accessToken(), null);
        String kick = "/v1/rooms/" + room.id() + "/members/" + kicked.userId() + "/kick";
        post(kick, room.owner().accessToken(), null);
        session(joinRequest(room.code(), "하나"));
        session(joinRequest(room.code(), "두리"));
        assertThat(delete(kick, room.owner().accessToken(), null).status()).isEqualTo(204);

        assertError(accept(room, leaver), 409, "NICKNAME_TAKEN");
        assertError(accept(room, kicked), 409, "NICKNAME_TAKEN");
    }

    @Test
    void someoneAlreadyInTheRoomIsNotAskedAgain() throws Exception {
        Room room = room();
        Session twin = session(joinRequest(room.code(), "지수"));
        forceNickname(twin, "방장");

        assertThat(accept(room, twin).status()).isEqualTo(200);
    }

    // ---- rename

    @Test
    void renamingToANameUsedInAnyOfMyRoomsIsRefusedAndChangesNothing() throws Exception {
        Room first = room();
        Room second = room();
        session(joinRequest(second.code(), "Taken Name"));
        Session me = session(joinRequest(first.code(), "나"));
        assertThat(accept(second, me).status()).isEqualTo(200);

        Response refused = patch(
                "/v1/me", me.accessToken(), Map.of("nickname", " taken   name", "profileColor", "#000000"));

        assertError(refused, 409, "NICKNAME_TAKEN");
        assertThat(nickname(me)).isEqualTo("나");
        assertThat(get("/v1/me", me.accessToken()).body().get("profileColor").asText()).isEqualTo("#3366FF");
    }

    @Test
    void changingOnlyCaseOrSpacingOfMyOwnNameIsAllowed() throws Exception {
        Room room = room();
        Session me = session(joinRequest(room.code(), "kim min"));

        assertThat(rename(me, "Kim  Min").status()).isEqualTo(200);
        assertThat(nickname(me)).isEqualTo("Kim Min");
    }

    @Test
    void anExistingDuplicateStaysAndItsOwnerCanStillSaveTheProfile() throws Exception {
        Room room = room();
        Session twin = session(joinRequest(room.code(), "지수"));
        forceNickname(twin, "방장");

        Response saved =
                patch("/v1/me", twin.accessToken(), Map.of("nickname", "방장", "profileColor", "#000000"));

        assertThat(saved.status()).isEqualTo(200);
        assertThat(patch("/v1/me", room.owner().accessToken(), Map.of("nickname", "방장")).status())
                .isEqualTo(200);
        assertThat(nickname(twin)).isEqualTo("방장");
        assertThat(rename(twin, "지수").status()).isEqualTo(200);
    }

    @Test
    void roomsILeftDoNotCountWhenRenaming() throws Exception {
        Room first = room();
        Room second = room();
        session(joinRequest(second.code(), "예린"));
        Session me = session(joinRequest(first.code(), "나"));
        accept(second, me);
        post("/v1/rooms/" + second.id() + "/leave", me.accessToken(), null);

        assertThat(rename(me, "예린").status()).isEqualTo(200);
    }

    // ---- ways that do not check

    @Test
    void recoveringWithAPasswordDoesNotCheckTheName() throws Exception {
        Room room = room();
        Session twin = session(exchange(
                HttpMethod.POST,
                "/v1/invites/" + room.code() + "/join",
                Map.of("nickname", "지수", "profileColor", "#3366FF", "ageConfirmed", true, "pin", "482915"),
                Map.of(),
                null));
        forceNickname(twin, "방장");

        assertThat(post(
                                "/v1/invites/" + room.code() + "/recover",
                                null,
                                Map.of("userId", twin.userId(), "pin", "482915"))
                        .status())
                .isEqualTo(200);
    }

    @Test
    void aKakaoMergeThatPutsTwoOfTheSameNameIntoARoomGoesThrough() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session account = login(kakaoId);
        patch("/v1/me", account.accessToken(), Map.of("nickname", "방장", "ageConfirmed", true));
        Session guest = session(joinRequest(room.code(), "손님"));

        Response linked = post(
                "/v1/me/kakao", guest.accessToken(), Map.of("code", "valid:" + kakaoId, "redirectUri", REDIRECT_URI));

        assertThat(linked.status()).isEqualTo(200);
        assertThat(previewNames(room)).containsExactly("방장", "방장");
    }

    // ---- at the same moment

    @Test
    void aJoinWaitsForTheRoomAndSeesTheNameTakenMeanwhile() throws Exception {
        Room room = room();
        Session other = session(joinRequest(room.code(), "먼저"));

        int status = whileLocked(
                LOCK_ROOM,
                uuid(room.id()),
                () -> joinRequest(room.code(), "나중").getStatus(),
                () -> forceNickname(other, "나중"));

        assertThat(status).isEqualTo(409);
    }

    @Test
    void aRenameWaitsForTheRoomAndSeesTheNameTakenMeanwhile() throws Exception {
        Room room = room();
        Session other = session(joinRequest(room.code(), "먼저"));
        Session me = session(joinRequest(room.code(), "나"));

        Response response = whileLocked(
                LOCK_ROOM, uuid(room.id()), () -> rename(me, "새 이름"), () -> forceNickname(other, "새 이름"));

        assertError(response, 409, "NICKNAME_TAKEN");
    }

    @Test
    void ofTwoJoiningWithOneNameExactlyOneGetsIn() throws Exception {
        for (int round = 0; round < 5; round++) {
            Room room = room();
            String code = room.code();

            List<Integer> statuses = together(
                    () -> joinRequest(code, "쌍둥이").getStatus(), () -> joinRequest(code, "쌍둥이").getStatus());

            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(currentMembers(room.id())).isEqualTo(2);
        }
    }

    @Test
    void ofARenameAndAJoinToOneNameExactlyOneSucceeds() throws Exception {
        for (int round = 0; round < 5; round++) {
            Room room = room();
            Session me = session(joinRequest(room.code(), "나"));

            List<Integer> statuses = together(
                    () -> rename(me, "겹침").status(),
                    () -> joinRequest(room.code(), "겹침").getStatus());

            assertThat(statuses).containsOnlyOnce(200).containsOnlyOnce(409);
        }
    }

    @Test
    void ofTwoMembersRenamingToOneNameExactlyOneSucceeds() throws Exception {
        for (int round = 0; round < 5; round++) {
            Room first = room();
            Room second = room();
            Session one = session(joinRequest(first.code(), "하나"));
            Session two = session(joinRequest(first.code(), "두리"));
            accept(second, one);
            accept(second, two);

            List<Integer> statuses =
                    together(() -> rename(one, "셋").status(), () -> rename(two, "셋").status());

            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        }
    }

    // ----

    private Response accept(Room room, Session who) throws Exception {
        return post("/v1/invites/" + room.code() + "/accept", who.accessToken(), null);
    }

    private Response rename(Session who, String nickname) throws Exception {
        return patch("/v1/me", who.accessToken(), Map.of("nickname", nickname));
    }

    private String nickname(Session who) throws Exception {
        return get("/v1/me", who.accessToken()).body().get("nickname").asText();
    }

    /** A duplicate as the rule finds them from before, or as a merge makes them. */
    private void forceNickname(Session who, String nickname) {
        jdbc.sql("UPDATE users SET nickname = :nickname WHERE id = :id")
                .param("nickname", nickname)
                .param("id", uuid(who.userId()))
                .update();
    }

    private List<String> previewNames(Room room) throws Exception {
        List<String> names = new ArrayList<>();
        get("/v1/rooms/" + room.id(), room.owner().accessToken())
                .body()
                .get("memberPreview")
                .forEach(member -> names.add(member.get("nickname").asText()));
        return names;
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    private int currentMembers(String roomId) {
        return jdbc.sql("SELECT count(*) FROM room_members WHERE room_id = :id AND left_at IS NULL")
                .param("id", UUID.fromString(roomId))
                .query(Integer.class)
                .single();
    }

    private static List<Integer> together(Callable<Integer> first, Callable<Integer> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier start = new CyclicBarrier(2);
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> call : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
