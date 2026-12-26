package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Album listing, hearts, blocks and reports. */
class AlbumTest extends IntegrationTest {

    @Test
    void albumIsNewestFirstAndPagesWithACursor() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        List<String> uploaded = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            uploaded.add(uploadPhoto(owner, gatheringId).get("id").asText());
        }
        // A pending upload never shows.
        startUpload(owner, gatheringId, newHash(), "camera");

        Response first = get("/v1/gatherings/" + gatheringId + "/photos?limit=2", owner.accessToken());
        Response second = get(
                "/v1/gatherings/" + gatheringId + "/photos?limit=2&cursor=" + first.body().get("nextCursor").asText(),
                owner.accessToken());
        Response third = get(
                "/v1/gatherings/" + gatheringId + "/photos?limit=2&cursor=" + second.body().get("nextCursor").asText(),
                owner.accessToken());

        assertThat(ids(first)).containsExactly(uploaded.get(4), uploaded.get(3));
        assertThat(ids(second)).containsExactly(uploaded.get(2), uploaded.get(1));
        assertThat(ids(third)).containsExactly(uploaded.get(0));
        assertThat(third.body().get("nextCursor").isNull()).isTrue();

        // Default sort is "recent"; without a limit everything fits in one page here.
        Response all = get("/v1/gatherings/" + gatheringId + "/photos?sort=recent", owner.accessToken());
        assertThat(ids(all)).hasSize(5);
        assertThat(all.body().get("nextCursor").isNull()).isTrue();

        assertError(get("/v1/gatherings/" + gatheringId + "/photos?sort=oldest", owner.accessToken()), 400, "VALIDATION");
        assertError(get("/v1/gatherings/" + gatheringId + "/photos?cursor=garbage", owner.accessToken()), 400, "VALIDATION");
        assertError(get("/v1/gatherings/" + UUID.randomUUID() + "/photos", owner.accessToken()), 404, "NOT_FOUND");
    }

    @Test
    void albumCanBeFilteredByFriendAndSortedByHearts() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session third = newUser("셋째");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(third, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String ownersOld = uploadPhoto(owner, gatheringId).get("id").asText();
        String friends = uploadPhoto(friend, gatheringId).get("id").asText();
        String ownersNew = uploadPhoto(owner, gatheringId).get("id").asText();
        String noHearts = uploadPhoto(friend, gatheringId).get("id").asText();
        // friends: 2 hearts, ownersOld: 1 heart, ownersNew: 1 heart, noHearts: 0.
        put("/v1/photos/" + friends + "/heart", owner.accessToken(), null);
        put("/v1/photos/" + friends + "/heart", third.accessToken(), null);
        put("/v1/photos/" + ownersOld + "/heart", third.accessToken(), null);
        put("/v1/photos/" + ownersNew + "/heart", friend.accessToken(), null);

        Response byOwner = get(
                "/v1/gatherings/" + gatheringId + "/photos?uploaderId=" + owner.userId(), friend.accessToken());
        assertThat(ids(byOwner)).containsExactly(ownersNew, ownersOld);

        // Most hearts first; equal hearts newest first.
        Response byHearts = get("/v1/gatherings/" + gatheringId + "/photos?sort=hearts", third.accessToken());
        assertThat(ids(byHearts)).containsExactly(friends, ownersNew, ownersOld, noHearts);
        assertThat(byHearts.body().get("photos").get(0).get("heartCount").asInt()).isEqualTo(2);
        // "hearted" is the viewer's own heart.
        assertThat(byHearts.body().get("photos").get(0).get("hearted").asBoolean()).isTrue();
        assertThat(byHearts.body().get("photos").get(1).get("hearted").asBoolean()).isFalse();

        // Paging keeps the heart order.
        Response page1 = get("/v1/gatherings/" + gatheringId + "/photos?sort=hearts&limit=3", owner.accessToken());
        Response page2 = get(
                "/v1/gatherings/" + gatheringId + "/photos?sort=hearts&limit=3&cursor="
                        + page1.body().get("nextCursor").asText(),
                owner.accessToken());
        assertThat(ids(page1)).containsExactly(friends, ownersNew, ownersOld);
        assertThat(ids(page2)).containsExactly(noHearts);
    }

    @Test
    void heartIsOncePerPersonPerPhoto() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        String pendingId = startUpload(owner, gatheringId, newHash(), "camera").body().get("photo").get("id").asText();

        Response once = put("/v1/photos/" + photoId + "/heart", friend.accessToken(), null);
        Response twice = put("/v1/photos/" + photoId + "/heart", friend.accessToken(), null);
        Response own = put("/v1/photos/" + photoId + "/heart", owner.accessToken(), null);

        assertThat(once.status()).isEqualTo(200);
        assertThat(once.body().get("heartCount").asInt()).isEqualTo(1);
        assertThat(once.body().get("hearted").asBoolean()).isTrue();
        assertThat(twice.body().get("heartCount").asInt()).isEqualTo(1);
        assertThat(own.body().get("heartCount").asInt()).isEqualTo(2);

        Response removed = delete("/v1/photos/" + photoId + "/heart", friend.accessToken(), null);
        Response removedAgain = delete("/v1/photos/" + photoId + "/heart", friend.accessToken(), null);
        assertThat(removed.body().get("heartCount").asInt()).isEqualTo(1);
        assertThat(removed.body().get("hearted").asBoolean()).isFalse();
        assertThat(removedAgain.body().get("heartCount").asInt()).isEqualTo(1);
        assertThat(photoRow(photoId).get("heart_count")).isEqualTo(1);

        assertError(put("/v1/photos/" + photoId + "/heart", outsider.accessToken(), null), 403, "FORBIDDEN");
        assertError(put("/v1/photos/" + pendingId + "/heart", owner.accessToken(), null), 404, "NOT_FOUND");
        assertError(put("/v1/photos/" + UUID.randomUUID() + "/heart", owner.accessToken(), null), 404, "NOT_FOUND");
    }

    @Test
    void blockingHidesTheOtherPersonsPhotosFromTheBlockerOnly() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session third = newUser("셋째");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(third, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String ownersPhoto = uploadPhoto(owner, gatheringId).get("id").asText();
        String friendsPhoto = uploadPhoto(friend, gatheringId).get("id").asText();

        assertThat(put("/v1/blocks/" + friend.userId(), owner.accessToken(), null).status()).isEqualTo(204);
        // Blocking twice is the same as once.
        assertThat(put("/v1/blocks/" + friend.userId(), owner.accessToken(), null).status()).isEqualTo(204);

        assertThat(ids(get("/v1/gatherings/" + gatheringId + "/photos", owner.accessToken())))
                .containsExactly(ownersPhoto);
        assertThat(ids(get("/v1/gatherings/" + gatheringId + "/photos?sort=hearts", owner.accessToken())))
                .containsExactly(ownersPhoto);
        // Nobody else is affected, the blocked person included.
        assertThat(ids(get("/v1/gatherings/" + gatheringId + "/photos", third.accessToken())))
                .containsExactly(friendsPhoto, ownersPhoto);
        assertThat(ids(get("/v1/gatherings/" + gatheringId + "/photos", friend.accessToken())))
                .containsExactly(friendsPhoto, ownersPhoto);

        Response blocks = get("/v1/blocks", owner.accessToken());
        assertThat(blocks.status()).isEqualTo(200);
        assertThat(blocks.body().get("users")).hasSize(1);
        assertThat(blocks.body().get("users").get(0).get("userId").asText()).isEqualTo(friend.userId());
        assertThat(blocks.body().get("users").get(0).get("nickname").asText()).isEqualTo("친구");
        assertThat(blocks.body().get("users").get(0).get("profileColor").asText()).isEqualTo("#FF8800");
        assertThat(get("/v1/blocks", friend.accessToken()).body().get("users")).isEmpty();

        assertThat(delete("/v1/blocks/" + friend.userId(), owner.accessToken(), null).status()).isEqualTo(204);
        assertThat(delete("/v1/blocks/" + friend.userId(), owner.accessToken(), null).status()).isEqualTo(204);
        assertThat(ids(get("/v1/gatherings/" + gatheringId + "/photos", owner.accessToken())))
                .containsExactly(friendsPhoto, ownersPhoto);
        assertThat(get("/v1/blocks", owner.accessToken()).body().get("users")).isEmpty();

        assertError(put("/v1/blocks/" + owner.userId(), owner.accessToken(), null), 400, "VALIDATION");
        assertError(put("/v1/blocks/" + UUID.randomUUID(), owner.accessToken(), null), 404, "NOT_FOUND");
    }

    @Test
    void aReportIsStoredAndTheOperatorIsToldRightAway() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();

        Response reported =
                post("/v1/reports", friend.accessToken(), Map.of("photoId", photoId, "reason", "  불쾌한 사진이에요  "));

        assertThat(reported.status()).isEqualTo(204);
        Map<String, Object> row = jdbc.sql("SELECT * FROM reports WHERE photo_id = :photoId")
                .param("photoId", UUID.fromString(photoId))
                .query()
                .singleRow();
        assertThat(row.get("reporter_id")).isEqualTo(UUID.fromString(friend.userId()));
        assertThat(row.get("target_user_id")).isEqualTo(UUID.fromString(owner.userId()));
        assertThat(row.get("reason")).isEqualTo("불쾌한 사진이에요");
        assertThat(row.get("status")).isEqualTo("open");
        // Told before the request returned, not by a later job.
        assertThat(operatorNotices.notices)
                .anySatisfy(notice -> {
                    assertThat(notice.reportId()).isEqualTo(row.get("id"));
                    assertThat(notice.photoId()).isEqualTo(UUID.fromString(photoId));
                    assertThat(notice.reason()).isEqualTo("불쾌한 사진이에요");
                });
        // The photo itself is untouched: nobody but the uploader can take a photo out.
        assertThat(photoStatus(photoId)).isEqualTo("ready");

        assertError(post("/v1/reports", friend.accessToken(), Map.of("photoId", photoId, "reason", " ")), 400, "VALIDATION");
        assertError(post("/v1/reports", friend.accessToken(), Map.of("reason", "사유")), 400, "VALIDATION");
        assertError(
                post("/v1/reports", friend.accessToken(), Map.of("photoId", UUID.randomUUID().toString(), "reason", "사유")),
                404,
                "NOT_FOUND");
        assertError(post("/v1/reports", outsider.accessToken(), Map.of("photoId", photoId, "reason", "사유")), 403, "FORBIDDEN");
    }

    @Test
    void aReportIsKeptEvenWhenTheOperatorCannotBeReached() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();

        operatorNotices.fail = true;
        try {
            assertThat(post("/v1/reports", owner.accessToken(), Map.of("photoId", photoId, "reason", "사유")).status())
                    .isEqualTo(204);
        } finally {
            operatorNotices.fail = false;
        }

        assertThat(jdbc.sql("SELECT count(*) FROM reports WHERE photo_id = :photoId")
                        .param("photoId", UUID.fromString(photoId))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
    }


    @Test
    void gatheringDetailTellsTheImportDeadlineAndThePhotosPerUploader() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session blockedOne = newUser("차단된 친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(blockedOne, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        uploadPhoto(owner, gatheringId);
        uploadPhoto(friend, gatheringId);
        uploadPhoto(friend, gatheringId);
        String removed = uploadPhoto(friend, gatheringId).get("id").asText();
        uploadPhoto(blockedOne, gatheringId);
        // Neither a removed photo nor a pending one counts.
        assertThat(delete("/v1/photos/" + removed, friend.accessToken(), null).status()).isEqualTo(204);
        uploadFilesOnly(owner, gatheringId);
        put("/v1/blocks/" + blockedOne.userId(), owner.accessToken(), null);

        JsonNode open = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        // Open gathering: nothing stops being accepted yet.
        assertThat(open.get("importDeadline").isNull()).isTrue();
        // Most photos first; the blocked member's photos are left out, as in the album.
        assertThat(open.get("uploaderCounts")).hasSize(2);
        assertThat(open.get("uploaderCounts").get(0).get("userId").asText()).isEqualTo(friend.userId());
        assertThat(open.get("uploaderCounts").get(0).get("count").asInt()).isEqualTo(2);
        assertThat(open.get("uploaderCounts").get(1).get("userId").asText()).isEqualTo(owner.userId());
        assertThat(open.get("uploaderCounts").get(1).get("count").asInt()).isEqualTo(1);
        // Someone who blocked nobody sees all three uploaders.
        assertThat(get("/v1/gatherings/" + gatheringId, friend.accessToken()).body().get("uploaderCounts")).hasSize(3);

        JsonNode closed = post("/v1/gatherings/" + gatheringId + "/end", owner.accessToken(), null).body();
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        // Configured import window is 24 hours after the end.
        assertThat(java.time.Instant.parse(detail.get("importDeadline").asText()))
                .isEqualTo(java.time.Instant.parse(closed.get("endedAt").asText()).plus(java.time.Duration.ofHours(24)));

        // A gathering without photos has an empty list.
        aDayPasses(roomId);
        String emptyGathering = startGathering(owner, roomId);
        assertThat(get("/v1/gatherings/" + emptyGathering, owner.accessToken()).body().get("uploaderCounts")).isEmpty();
    }

    private static List<String> ids(Response response) {
        assertThat(response.status()).isEqualTo(200);
        List<String> ids = new ArrayList<>();
        for (JsonNode photo : response.body().get("photos")) {
            ids.add(photo.get("id").asText());
        }
        return ids;
    }
}
