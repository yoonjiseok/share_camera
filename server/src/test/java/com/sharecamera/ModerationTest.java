package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

/** The room creator's tools (CLAUDE.md "방 관리"). */
@TestPropertySource(properties = {"app.moderation.removal-batch-size=2", "app.moderation.max-photos-per-request=5"})
class ModerationTest extends HardeningSupport {

    private record Room(Session creator, String id, Session guest, String gatheringId) {}

    private Room room() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "행사");
        Session guest = newGuest("하객", roomId, creator);
        return new Room(creator, roomId, guest, startGathering(creator, roomId));
    }

    private String upload(Session who, String gatheringId) throws Exception {
        return uploadPhoto(who, gatheringId).get("id").asText();
    }

    private Response removeMany(Session who, String roomId, List<String> ids) throws Exception {
        return post("/v1/rooms/" + roomId + "/photos/remove", who.accessToken(), Map.of("photoIds", ids));
    }

    private Response removeAll(Session who, String roomId, String userId) throws Exception {
        return post("/v1/rooms/" + roomId + "/members/" + userId + "/photos/remove", who.accessToken(), null);
    }

    private Response kick(Session who, String roomId, String userId, boolean removePhotos) throws Exception {
        return post(
                "/v1/rooms/" + roomId + "/members/" + userId + "/kick",
                who.accessToken(),
                Map.of("removePhotos", removePhotos));
    }

    private Response unkick(Session who, String roomId, String userId) throws Exception {
        return delete("/v1/rooms/" + roomId + "/members/" + userId + "/kick", who.accessToken(), null);
    }

    private int gatheringCount(String gatheringId) {
        return jdbc.sql("SELECT photo_count FROM gatherings WHERE id = :id")
                .param("id", uuid(gatheringId))
                .query(Integer.class)
                .single();
    }

    // ---- photos

    @Test
    void theCreatorTakesOutAnotherPersonsPhotoThroughTheSameRemovalPath() throws Exception {
        Room room = room();
        String photoId = upload(room.guest(), room.gatheringId());
        put("/v1/photos/" + photoId + "/heart", room.creator().accessToken(), null);
        String key = (String) photoRow(photoId).get("original_key");

        assertThat(delete("/v1/photos/" + photoId, room.creator().accessToken(), null).status()).isEqualTo(204);

        assertThat(photoStatus(photoId)).isEqualTo("removed");
        assertThat(photoRow(photoId).get("removed_by")).isEqualTo(uuid(room.creator().userId()));
        assertThat(queuedDeletions(photoId)).isEqualTo(3);
        assertThat(key).startsWith("photos/");
        assertThat(gatheringCount(room.gatheringId())).isZero();
        // Again: nothing to do, and nothing is queued twice.
        assertThat(delete("/v1/photos/" + photoId, room.creator().accessToken(), null).status()).isEqualTo(204);
        assertThat(queuedDeletions(photoId)).isEqualTo(3);
    }

    @Test
    void theUploaderIsRecordedWhenTheyTakeTheirOwnPhotoOut() throws Exception {
        Room room = room();
        String photoId = upload(room.guest(), room.gatheringId());

        assertThat(delete("/v1/photos/" + photoId, room.guest().accessToken(), null).status()).isEqualTo(204);

        assertThat(photoRow(photoId).get("removed_by")).isEqualTo(uuid(room.guest().userId()));
    }

    @Test
    void aListOfPhotosIsRemovedAtOnceAndOnlyWhatIsStillThereCounts() throws Exception {
        Room room = room();
        String first = upload(room.guest(), room.gatheringId());
        String second = upload(room.creator(), room.gatheringId());
        String pending = uploadFilesOnly(room.guest(), room.gatheringId());

        Response response = removeMany(room.creator(), room.id(), List.of(first, second, pending, first));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().get("removedCount").asInt()).isEqualTo(3);
        for (String id : List.of(first, second, pending)) {
            assertThat(photoStatus(id)).isEqualTo("removed");
            assertThat(queuedDeletions(id)).isEqualTo(3);
        }
        assertThat(removeMany(room.creator(), room.id(), List.of(first, second)).body().get("removedCount").asInt())
                .isZero();
        assertThat(queuedDeletions(first)).isEqualTo(3);
    }

    @Test
    void theListIsBounded() throws Exception {
        Room room = room();
        List<String> six = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            six.add(UUID.randomUUID().toString());
        }
        assertError(removeMany(room.creator(), room.id(), six), 400, "VALIDATION");
        assertError(removeMany(room.creator(), room.id(), List.of()), 400, "VALIDATION");
        assertError(
                post("/v1/rooms/" + room.id() + "/photos/remove", room.creator().accessToken(), Map.of()),
                400,
                "VALIDATION");
    }

    @Test
    void aPhotoOfAnotherRoomRefusesTheWholeRequest() throws Exception {
        Room mine = room();
        Room other = room();
        String own = upload(mine.guest(), mine.gatheringId());
        String foreign = upload(other.guest(), other.gatheringId());

        assertError(removeMany(mine.creator(), mine.id(), List.of(own, foreign)), 404, "NOT_FOUND");
        assertError(
                removeMany(mine.creator(), mine.id(), List.of(own, UUID.randomUUID().toString())), 404, "NOT_FOUND");
        assertError(delete("/v1/photos/" + foreign, mine.creator().accessToken(), null), 403, "FORBIDDEN");
        // "All of one person" stays inside the room too.
        assertError(removeAll(mine.creator(), mine.id(), other.guest().userId()), 404, "NOT_FOUND");
        assertError(kick(mine.creator(), mine.id(), other.guest().userId(), true), 404, "NOT_FOUND");

        assertThat(photoStatus(own)).isEqualTo("ready");
        assertThat(photoStatus(foreign)).isEqualTo("ready");
    }

    @Test
    void removingAllOfOnePersonNeverReachesTheirOtherRooms() throws Exception {
        Room mine = room();
        Room other = room();
        // Both rooms' guests are "하객", and one room cannot hold two.
        patch("/v1/me", mine.guest().accessToken(), Map.of("nickname", "두 방 하객"));
        join(mine.guest(), other.id(), other.creator());
        String here = upload(mine.guest(), mine.gatheringId());
        String there = upload(mine.guest(), other.gatheringId());

        assertThat(kick(mine.creator(), mine.id(), mine.guest().userId(), true).status()).isEqualTo(200);

        assertThat(photoStatus(here)).isEqualTo("removed");
        assertThat(photoStatus(there)).isEqualTo("ready");
        assertThat(get("/v1/rooms/" + other.id(), mine.guest().accessToken()).status()).isEqualTo(200);
        assertThat(refresh(mine.guest().refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void onlyTheCreatorWhileAMemberModerates() throws Exception {
        Room room = room();
        Session member = newGuest("다른 하객", room.id(), room.creator());
        Room other = room();
        String photoId = upload(room.guest(), room.gatheringId());

        for (Session who : List.of(member, other.creator())) {
            assertNobody(who, room, photoId);
        }
        assertThat(post("/v1/rooms/" + room.id() + "/leave", room.creator().accessToken(), null).status())
                .isEqualTo(204);
        assertNobody(room.creator(), room, photoId);

        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(jdbc.sql("SELECT count(*) FROM room_members WHERE room_id = :id AND kicked_at IS NOT NULL")
                        .param("id", uuid(room.id()))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    private void assertNobody(Session who, Room room, String photoId) throws Exception {
        assertError(delete("/v1/photos/" + photoId, who.accessToken(), null), 403, "FORBIDDEN");
        assertError(removeMany(who, room.id(), List.of(photoId)), 403, "FORBIDDEN");
        assertError(removeAll(who, room.id(), room.guest().userId()), 403, "FORBIDDEN");
        assertError(kick(who, room.id(), room.guest().userId(), true), 403, "FORBIDDEN");
        assertError(unkick(who, room.id(), room.guest().userId()), 403, "FORBIDDEN");
        assertError(get("/v1/rooms/" + room.id() + "/kicked", who.accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void inAFreeRoomRemovingAVisiblePhotoUnlocksTheOldestLockedOne() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "우리 방");
        Session guest = newGuest("하객", roomId, creator);
        String gatheringId = startLimitedGathering(creator, roomId);
        String visible = upload(guest, gatheringId);
        seedReadyPhotos(gatheringId, creator, 99);
        String lockedFirst = upload(guest, gatheringId);
        String lockedSecond = upload(guest, gatheringId);
        assertThat(photoLocked(lockedSecond)).isTrue();

        // A locked one frees no place.
        removeMany(creator, roomId, List.of(lockedSecond));
        assertThat(photoLocked(lockedFirst)).isTrue();

        removeMany(creator, roomId, List.of(visible));
        assertThat(photoLocked(lockedFirst)).isFalse();
    }

    @Test
    void allPhotosOfOnePersonGoInBatchesWhateverTheirState() throws Exception {
        Room room = room();
        endGathering(room.creator(), room.gatheringId());
        aDayPasses(room.id());
        String second = startGathering(room.creator(), room.id());
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(upload(room.guest(), second));
        }
        ids.add(upload(room.guest(), room.gatheringId()));
        ids.add(uploadFilesOnly(room.guest(), second));
        String kept = upload(room.creator(), second);

        Response response = removeAll(room.creator(), room.id(), room.guest().userId());

        assertThat(response.body().get("removedCount").asInt()).isEqualTo(5);
        for (String id : ids) {
            assertThat(photoStatus(id)).isEqualTo("removed");
            assertThat(queuedDeletions(id)).isEqualTo(3);
        }
        assertThat(photoStatus(kept)).isEqualTo("ready");
        assertThat(gatheringCount(second)).isEqualTo(1);
        assertThat(gatheringCount(room.gatheringId())).isZero();
        // Safe to repeat, and the person is still a member.
        assertThat(removeAll(room.creator(), room.id(), room.guest().userId())
                        .body().get("removedCount").asInt())
                .isZero();
        assertThat(get("/v1/rooms/" + room.id(), room.guest().accessToken()).status()).isEqualTo(200);
    }

    @Test
    void inAPrepaidRoomTheCapCountsGoDownAndTheStagingFileOfAnUnfinishedUploadWaits() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "결혼식");
        prepay(roomId, "small", seoulDay(1));
        Session guest = newGuest("하객", roomId, creator);
        String gatheringId = eventGathering(roomId);
        upload(guest, gatheringId);
        String pending = uploadFilesOnly(guest, gatheringId);

        Response before = get("/v1/rooms/" + roomId, guest.accessToken());
        assertThat(before.body().get("prepaid").get("photoCount").asInt()).isEqualTo(1);

        assertThat(removeAll(creator, roomId, guest.userId()).body().get("removedCount").asInt()).isEqualTo(2);

        assertThat(get("/v1/rooms/" + roomId, guest.accessToken()).body().get("prepaid").get("photoCount").asInt())
                .isZero();
        // The upload address may still be used, so its file is not deleted before it died.
        assertThat(jdbc.sql("SELECT count(*) FROM storage_deletions WHERE object_key = :key AND due_at > :later")
                        .param("key", photoRow(pending).get("original_key"))
                        .param("later", java.sql.Timestamp.from(Instant.now().plusSeconds(1800)))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }

    // ---- kicking

    @Test
    void aKickedParticipantIsRefusedEverywhereInTheRoomAtOnce() throws Exception {
        Room room = room();
        String roomId = room.id();
        String code = createInvite(room.creator(), roomId);
        String own = upload(room.guest(), room.gatheringId());
        String others = upload(room.creator(), room.gatheringId());
        String pending = uploadFilesOnly(room.guest(), room.gatheringId());

        Response kicked = kick(room.creator(), roomId, room.guest().userId(), false);

        assertThat(kicked.status()).isEqualTo(200);
        assertThat(kicked.body().get("removedPhotoCount").asInt()).isZero();
        // Kept, but what was still being uploaded is dropped.
        assertThat(photoStatus(own)).isEqualTo("ready");
        assertThat(photoStatus(pending)).isEqualTo("removed");
        assertThat(queuedDeletions(pending)).isEqualTo(3);

        String token = room.guest().accessToken();
        assertError(get("/v1/rooms/" + roomId, token), 403, "FORBIDDEN");
        assertError(get("/v1/rooms/" + roomId + "/members", token), 403, "FORBIDDEN");
        assertError(get("/v1/gatherings/" + room.gatheringId(), token), 403, "FORBIDDEN");
        assertError(get("/v1/gatherings/" + room.gatheringId() + "/photos", token), 403, "FORBIDDEN");
        assertError(get("/v1/photos/" + others + "/original-url", token), 403, "FORBIDDEN");
        assertError(put("/v1/photos/" + others + "/heart", token, null), 403, "FORBIDDEN");
        assertError(startUpload(room.guest(), room.gatheringId(), newHash(), "camera"), 403, "FORBIDDEN");
        assertError(post("/v1/photos/" + own + "/complete", token, null), 403, "FORBIDDEN");
        assertError(post("/v1/photos/" + pending + "/complete", token, null), 404, "NOT_FOUND");
        assertError(get("/v1/rooms/" + roomId + "/invite", token), 403, "FORBIDDEN");
        assertError(post("/v1/rooms/" + roomId + "/invites", token, null), 403, "FORBIDDEN");
        assertThat(get("/v1/rooms", token).body().get("rooms")).isEmpty();
        assertError(post("/v1/invites/" + code + "/accept", token, null), 403, "KICKED_FROM_ROOM");
        // A new link does not let the same participant back either.
        String fresh = createInvite(room.creator(), roomId);
        assertError(post("/v1/invites/" + fresh + "/accept", token, null), 403, "KICKED_FROM_ROOM");
        assertThat(refresh(room.guest().refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void kickingWithPhotosRemovesThemAll() throws Exception {
        Room room = room();
        String first = upload(room.guest(), room.gatheringId());
        String second = upload(room.guest(), room.gatheringId());
        String third = upload(room.guest(), room.gatheringId());
        String pending = uploadFilesOnly(room.guest(), room.gatheringId());

        Response kicked = kick(room.creator(), room.id(), room.guest().userId(), true);

        assertThat(kicked.body().get("removedPhotoCount").asInt()).isEqualTo(4);
        for (String id : List.of(first, second, third, pending)) {
            assertThat(photoStatus(id)).isEqualTo("removed");
            assertThat(queuedDeletions(id)).isEqualTo(3);
        }
        assertThat(kick(room.creator(), room.id(), room.guest().userId(), true)
                        .body().get("removedPhotoCount").asInt())
                .isZero();
    }

    @Test
    void theCreatorCannotKickThemselvesAndIsTheOnlyPayer() throws Exception {
        Room room = room();
        subscribe(room.id());

        assertError(kick(room.creator(), room.id(), room.creator().userId(), true), 400, "VALIDATION");

        assertThat(jdbc.sql("SELECT payer_id FROM subscriptions WHERE room_id = :id")
                        .param("id", uuid(room.id()))
                        .query((rs, n) -> rs.getObject(1, UUID.class))
                        .single())
                .isEqualTo(creatorOf(room.id()));
        assertThat(get("/v1/rooms/" + room.id(), room.creator().accessToken()).status()).isEqualTo(200);
    }

    @Test
    void kickingFreesTheSeat() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "꽉 찬 방");
        Session guest = newGuest("하객", roomId, creator);
        seedMembers(roomId, 4);
        String code = createInvite(creator, roomId);
        assertError(asResponse(joinRequest(code, "일곱 번째")), 409, "ROOM_FULL");

        kick(creator, roomId, guest.userId(), false);

        assertThat(joinRequest(code, "일곱 번째").getStatus()).isEqualTo(200);
    }

    @Test
    void aKickCanBeUndoneAndThePersonJoinsAgainWithoutTheirRemovedPhotos() throws Exception {
        Room room = room();
        String photoId = upload(room.guest(), room.gatheringId());
        kick(room.creator(), room.id(), room.guest().userId(), true);
        String code = createInvite(room.creator(), room.id());

        assertThat(unkick(room.creator(), room.id(), room.guest().userId()).status()).isEqualTo(204);
        assertThat(unkick(room.creator(), room.id(), room.guest().userId()).status()).isEqualTo(204);

        // Undoing does not put them back by itself.
        assertError(get("/v1/rooms/" + room.id(), room.guest().accessToken()), 403, "FORBIDDEN");
        assertThat(post("/v1/invites/" + code + "/accept", room.guest().accessToken(), null).status())
                .isEqualTo(200);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
        assertError(unkick(room.creator(), room.id(), UUID.randomUUID().toString()), 404, "NOT_FOUND");
    }

    @Test
    void someoneWhoLeftCanStillBeKeptOut() throws Exception {
        Room room = room();
        String code = createInvite(room.creator(), room.id());
        post("/v1/rooms/" + room.id() + "/leave", room.guest().accessToken(), null);

        assertThat(kick(room.creator(), room.id(), room.guest().userId(), false).status()).isEqualTo(200);

        assertError(
                post("/v1/invites/" + code + "/accept", room.guest().accessToken(), null), 403, "KICKED_FROM_ROOM");
    }

    @Test
    void passwordRecoveryNeitherListsNorAcceptsAKickedParticipant() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "우리 방");
        String code = createInvite(creator, roomId);
        Session guest = session(exchange(
                org.springframework.http.HttpMethod.POST,
                "/v1/invites/" + code + "/join",
                Map.of("nickname", "하객", "profileColor", "#3366FF", "ageConfirmed", true, "pin", "482913"),
                Map.of(),
                null));
        assertThat(get("/v1/invites/" + code + "/members-with-pin", null).body().get("members")).hasSize(1);

        kick(creator, roomId, guest.userId(), false);

        assertThat(get("/v1/invites/" + code + "/members-with-pin", null).body().get("members")).isEmpty();
        Response recovery =
                post("/v1/invites/" + code + "/recover", null, Map.of("userId", guest.userId(), "pin", "482913"));
        Response wrong = post(
                "/v1/invites/" + code + "/recover",
                null,
                Map.of("userId", UUID.randomUUID().toString(), "pin", "482913"));
        assertError(recovery, 401, "UNAUTHORIZED");
        assertThat(recovery.body()).isEqualTo(wrong.body());
    }

    // ---- Kakao merge

    private MockHttpServletResponse link(Session who, String kakaoId) throws Exception {
        return exchange(
                org.springframework.http.HttpMethod.POST,
                "/v1/me/kakao",
                Map.of("code", "valid:" + kakaoId, "redirectUri", REDIRECT_URI),
                Map.of("Authorization", "Bearer " + who.accessToken()),
                null);
    }

    private Session kakaoMember(String kakaoId) throws Exception {
        Session session = login(kakaoId);
        patch("/v1/me", session.accessToken(), Map.of("nickname", "본계정", "ageConfirmed", true));
        return session;
    }

    @Test
    void mergingAKickedParticipantIntoAMemberKeepsThemKickedThere() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session account = kakaoMember(kakaoId);
        join(account, room.id(), room.creator());
        String unfinished = uploadFilesOnly(account, room.gatheringId());
        kick(room.creator(), room.id(), room.guest().userId(), false);

        Session merged = session(link(room.guest(), kakaoId));

        assertThat(merged.userId()).isEqualTo(account.userId());
        assertError(get("/v1/rooms/" + room.id(), merged.accessToken()), 403, "FORBIDDEN");
        String code = createInvite(room.creator(), room.id());
        assertError(post("/v1/invites/" + code + "/accept", merged.accessToken(), null), 403, "KICKED_FROM_ROOM");
        assertThat(photoStatus(unfinished)).isEqualTo("removed");
        assertThat(queuedDeletions(unfinished)).isEqualTo(3);
    }

    @Test
    void aNewGuestLinkingAKickedAccountIsKickedToo() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session account = kakaoMember(kakaoId);
        join(account, room.id(), room.creator());
        kick(room.creator(), room.id(), account.userId(), false);

        Session merged = session(link(room.guest(), kakaoId));

        assertError(get("/v1/rooms/" + room.id(), merged.accessToken()), 403, "FORBIDDEN");
        String code = createInvite(room.creator(), room.id());
        assertError(post("/v1/invites/" + code + "/accept", merged.accessToken(), null), 403, "KICKED_FROM_ROOM");
    }

    @Test
    void aKickIsKeptWhenOnlyTheKickedParticipantWasInTheRoom() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session account = kakaoMember(kakaoId);
        kick(room.creator(), room.id(), room.guest().userId(), false);

        Session merged = session(link(room.guest(), kakaoId));

        assertThat(merged.userId()).isEqualTo(account.userId());
        String code = createInvite(room.creator(), room.id());
        assertError(post("/v1/invites/" + code + "/accept", merged.accessToken(), null), 403, "KICKED_FROM_ROOM");
    }

    @Test
    void theCreatorIsNeverKeptOutOfTheirOwnRoomByAMerge() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session creator = kakaoMember(kakaoId);
        String roomId = createRoom(creator, "내 방");
        Session ownSecondBrowser = newGuest("나", roomId, creator);
        kick(creator, roomId, ownSecondBrowser.userId(), false);

        Session merged = session(link(ownSecondBrowser, kakaoId));

        assertThat(get("/v1/rooms/" + roomId, merged.accessToken()).status()).isEqualTo(200);
        assertThat(get("/v1/rooms/" + roomId + "/kicked", merged.accessToken())
                        .body().get("participants"))
                .isEmpty();
    }

    @Test
    void whoRemovedAPhotoFollowsAMerge() throws Exception {
        Room room = room();
        String kakaoId = uniqueProviderUserId();
        Session account = kakaoMember(kakaoId);
        String photoId = upload(room.guest(), room.gatheringId());
        delete("/v1/photos/" + photoId, room.guest().accessToken(), null);

        session(link(room.guest(), kakaoId));

        assertThat(photoRow(photoId).get("removed_by")).isEqualTo(uuid(account.userId()));
    }

    // ---- lists

    @Test
    void roomDetailShowsAPreviewAndTheCountOnly() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "큰 방");
        seedMembers(roomId, 9);

        JsonNode detail = get("/v1/rooms/" + roomId, creator.accessToken()).body();

        assertThat(detail.get("memberCount").asInt()).isEqualTo(10);
        assertThat(detail.get("memberPreview")).hasSize(8);
        assertThat(detail.get("memberPreview").get(0).get("userId").asText()).isEqualTo(creator.userId());
        assertThat(detail.get("memberPreview").get(0).get("isCreator").asBoolean()).isTrue();
        assertThat(detail.has("members")).isFalse();
    }

    private List<String> page(Session who, String roomId, String query) throws Exception {
        List<String> ids = new ArrayList<>();
        String cursor = null;
        do {
            Response response = get(
                    "/v1/rooms/" + roomId + "/members?limit=2&" + query + (cursor == null ? "" : "&cursor=" + cursor),
                    who.accessToken());
            assertThat(response.status()).isEqualTo(200);
            response.body().get("members").forEach(member -> ids.add(member.get("userId").asText()));
            cursor = response.body().get("nextCursor").isNull()
                    ? null
                    : response.body().get("nextCursor").asText();
        } while (cursor != null);
        return ids;
    }

    @Test
    void membersArePagedSearchedAndSorted() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "우리 방");
        Session kim = newGuest("Kim 민지", roomId, creator);
        Session lee = newGuest("이서연", roomId, creator);
        Session park = newGuest("박지민", roomId, creator);
        String gatheringId = startGathering(creator, roomId);
        upload(park, gatheringId);
        upload(park, gatheringId);
        upload(lee, gatheringId);

        assertThat(page(kim, roomId, "sort=joined"))
                .containsExactly(creator.userId(), kim.userId(), lee.userId(), park.userId());
        assertThat(page(creator, roomId, "sort=photos"))
                .containsExactly(park.userId(), lee.userId(), creator.userId(), kim.userId());
        assertThat(page(creator, roomId, "q=" + URLEncoder.encode("지", StandardCharsets.UTF_8)))
                .containsExactly(kim.userId(), park.userId());
        assertThat(page(creator, roomId, "q=kIm")).containsExactly(kim.userId());
        assertThat(page(creator, roomId, "q=%25")).isEmpty();

        JsonNode top = get("/v1/rooms/" + roomId + "/members?sort=photos&limit=1", creator.accessToken())
                .body().get("members").get(0);
        assertThat(top.get("photoCount").asInt()).isEqualTo(2);
        assertThat(top.get("joinedAt").asText()).isNotBlank();
        assertThat(top.get("isCreator").asBoolean()).isFalse();

        String cursor = get("/v1/rooms/" + roomId + "/members?limit=1", creator.accessToken())
                .body().get("nextCursor").asText();
        assertError(
                get("/v1/rooms/" + roomId + "/members?sort=photos&cursor=" + cursor, creator.accessToken()),
                400,
                "VALIDATION");
        assertError(get("/v1/rooms/" + roomId + "/members?sort=name", creator.accessToken()), 400, "VALIDATION");
        assertError(get("/v1/rooms/" + roomId + "/members?q=%00", creator.accessToken()), 400, "VALIDATION");
        assertError(get("/v1/rooms/" + roomId + "/members", newUser("남").accessToken()), 403, "FORBIDDEN");

        JsonNode uploaders = get("/v1/gatherings/" + gatheringId, creator.accessToken()).body().get("uploaderCounts");
        assertThat(uploaders.get(0).get("nickname").asText()).isEqualTo("박지민");
        assertThat(uploaders.get(0).get("profileColor").asText()).isEqualTo("#3366FF");
    }

    @Test
    void theKickedListIsSeparateForUndo() throws Exception {
        Room room = room();
        upload(room.guest(), room.gatheringId());
        kick(room.creator(), room.id(), room.guest().userId(), false);

        JsonNode list = get("/v1/rooms/" + room.id() + "/kicked", room.creator().accessToken())
                .body().get("participants");

        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("userId").asText()).isEqualTo(room.guest().userId());
        assertThat(list.get(0).get("nickname").asText()).isEqualTo("하객");
        assertThat(list.get(0).get("profileColor").asText()).isEqualTo("#3366FF");
        assertThat(list.get(0).get("kickedAt").asText()).isNotBlank();
        assertThat(list.get(0).get("photoCount").asInt()).isEqualTo(1);
        assertThat(get("/v1/rooms/" + room.id() + "/members", room.creator().accessToken())
                        .body().get("members"))
                .hasSize(1);
    }

    @Test
    void theCreatorIsToldWhileTheLinkIsOlderThanAKick() throws Exception {
        Room room = room();
        Session member = newGuest("다른 하객", room.id(), room.creator());
        String path = "/v1/rooms/" + room.id();
        assertThat(get(path, room.creator().accessToken()).body().get("inviteLinkPredatesKick").asBoolean())
                .isFalse();

        Response kicked = kick(room.creator(), room.id(), room.guest().userId(), false);

        assertThat(kicked.body().get("inviteLinkPredatesKick").asBoolean()).isTrue();
        assertThat(get(path, room.creator().accessToken()).body().get("inviteLinkPredatesKick").asBoolean())
                .isTrue();
        assertThat(get(path, member.accessToken()).body().get("inviteLinkPredatesKick").asBoolean())
                .isFalse();

        createInvite(room.creator(), room.id());

        assertThat(get(path, room.creator().accessToken()).body().get("inviteLinkPredatesKick").asBoolean())
                .isFalse();
    }

    @Test
    void someoneWhoLeftGetsNoAddressesFromCompletingAgain() throws Exception {
        Room room = room();
        String photoId = upload(room.guest(), room.gatheringId());
        post("/v1/rooms/" + room.id() + "/leave", room.guest().accessToken(), null);

        assertError(
                post("/v1/photos/" + photoId + "/complete", room.guest().accessToken(), null), 403, "FORBIDDEN");
    }
}
