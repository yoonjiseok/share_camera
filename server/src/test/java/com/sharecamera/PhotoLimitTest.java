package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Limit and lock decisions (CLAUDE.md "요금제 규칙" and "처리 규칙"). The configured free
 * limit is 100 photos per gathering, counted across the whole room.
 */
class PhotoLimitTest extends IntegrationTest {

    @Test
    void theRoomsFirstGatheringIsLimitedLikeAnyOther() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        seedReadyPhotos(gatheringId, owner, 99);

        JsonNode hundredth = uploadPhoto(owner, gatheringId);
        JsonNode overLimit = uploadPhoto(owner, gatheringId);

        assertThat(hundredth.get("locked").asBoolean()).isFalse();
        assertThat(overLimit.get("locked").asBoolean()).isTrue();
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("limitExempt").asBoolean()).isFalse();
        assertThat(detail.get("photoLimit").asInt()).isEqualTo(100);
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(100);
        assertThat(detail.get("lockedCount").asInt()).isEqualTo(1);
    }

    @Test
    void aGatheringThatWasOpenedWithoutALimitKeepsIt() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        exemptFromLimit(gatheringId);
        seedReadyPhotos(gatheringId, owner, 100);

        JsonNode photo = uploadPhoto(owner, gatheringId);

        assertThat(photo.get("locked").asBoolean()).isFalse();
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("limitExempt").asBoolean()).isTrue();
        assertThat(detail.get("photoLimit").isNull()).isTrue();
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(101);
        assertThat(detail.get("lockedCount").asInt()).isZero();
    }

    @Test
    void inAFreeRoomThe101stPhotoIsLocked() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        // The limit is the room's total: 60 by one member and 39 by another make 99.
        seedReadyPhotos(gatheringId, owner, 60);
        seedReadyPhotos(gatheringId, friend, 39);

        JsonNode hundredth = uploadPhoto(friend, gatheringId);
        Instant before = Instant.now();
        JsonNode overLimit = uploadPhoto(friend, gatheringId);

        assertThat(hundredth.get("locked").asBoolean()).isFalse();
        assertThat(hundredth.get("lockExpiresAt").isNull()).isTrue();
        assertThat(overLimit.get("locked").asBoolean()).isTrue();
        // Configured locked retention is 30 days.
        Instant lockExpiresAt = Instant.parse(overLimit.get("lockExpiresAt").asText());
        assertThat(lockExpiresAt).isBetween(before.plus(Duration.ofDays(30)).minusSeconds(5), Instant.now().plus(Duration.ofDays(30)));

        // It is uploaded all the same: the uploader sees their own photo as usual.
        assertThat(overLimit.get("status").asText()).isEqualTo("ready");
        assertThat(overLimit.get("mine").asBoolean()).isTrue();
        assertThat(httpGet(overLimit.get("thumbUrl").asText()).statusCode()).isEqualTo(200);
        String lockedId = overLimit.get("id").asText();
        assertThat(get("/v1/photos/" + lockedId + "/original-url", friend.accessToken()).status())
                .isEqualTo(200);

        // Everyone else sees it locked, with no file address.
        JsonNode seenByOwner = findInAlbum(owner, gatheringId, lockedId);
        assertThat(seenByOwner.get("locked").asBoolean()).isTrue();
        assertThat(seenByOwner.get("thumbUrl").isNull()).isTrue();
        assertThat(seenByOwner.get("previewUrl").isNull()).isTrue();
        assertThat(seenByOwner.get("lockExpiresAt").asText()).isNotBlank();
        assertError(get("/v1/photos/" + lockedId + "/original-url", owner.accessToken()), 403, "PHOTO_LOCKED");
        assertError(put("/v1/photos/" + lockedId + "/heart", owner.accessToken(), null), 403, "PHOTO_LOCKED");
        assertError(delete("/v1/photos/" + lockedId + "/heart", owner.accessToken(), null), 403, "PHOTO_LOCKED");

        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("limitExempt").asBoolean()).isFalse();
        assertThat(detail.get("photoLimit").asInt()).isEqualTo(100);
        assertThat(detail.get("photoCount").asInt()).isEqualTo(101);
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(100);
        assertThat(detail.get("lockedCount").asInt()).isEqualTo(1);
    }

    @Test
    void pendingAndRemovedPhotosDoNotCountTowardsTheLimit() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startLimitedGathering(owner, createRoom(owner, "우리 방"));
        seedReadyPhotos(gatheringId, owner, 98);
        // Started but never finished uploads.
        startUpload(owner, gatheringId, newHash(), "camera");
        startUpload(owner, gatheringId, newHash(), "camera");
        // Uploaded and taken out again.
        JsonNode removed = uploadPhoto(owner, gatheringId);
        assertThat(delete("/v1/photos/" + removed.get("id").asText(), owner.accessToken(), null).status())
                .isEqualTo(204);

        JsonNode ninetyNinth = uploadPhoto(owner, gatheringId);
        JsonNode hundredth = uploadPhoto(owner, gatheringId);
        JsonNode overLimit = uploadPhoto(owner, gatheringId);

        assertThat(ninetyNinth.get("locked").asBoolean()).isFalse();
        assertThat(hundredth.get("locked").asBoolean()).isFalse();
        assertThat(overLimit.get("locked").asBoolean()).isTrue();
    }

    @Test
    void uploadsFinishingTogetherAtTheLimitAreJudgedOneAtATime() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 97);

        // Six uploads are ready to complete; only three places are left under the limit.
        List<Session> uploaders = List.of(owner, friend, owner, friend, owner, friend);
        List<String> photoIds = new ArrayList<>();
        for (Session uploader : uploaders) {
            photoIds.add(uploadFilesOnly(uploader, gatheringId));
        }
        ExecutorService pool = Executors.newFixedThreadPool(uploaders.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < uploaders.size(); i++) {
            Session uploader = uploaders.get(i);
            String photoId = photoIds.get(i);
            Callable<Integer> complete = () -> {
                go.await();
                return post("/v1/photos/" + photoId + "/complete", uploader.accessToken(), null).status();
            };
            results.add(pool.submit(complete));
        }
        go.countDown();
        for (Future<Integer> result : results) {
            assertThat(result.get()).isEqualTo(200);
        }
        pool.shutdown();

        long locked = photoIds.stream().filter(this::photoLocked).count();
        assertThat(locked).isEqualTo(3);
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(100);
        assertThat(detail.get("lockedCount").asInt()).isEqualTo(3);
        assertThat(detail.get("photoCount").asInt()).isEqualTo(103);
    }

    @Test
    void takingAPhotoOutUnlocksTheOldestLockedOne() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 99);
        String visible = uploadPhoto(owner, gatheringId).get("id").asText();
        String lockedFirst = uploadPhoto(friend, gatheringId).get("id").asText();
        String lockedSecond = uploadPhoto(friend, gatheringId).get("id").asText();
        String lockedThird = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(visible)).isFalse();
        assertThat(photoLocked(lockedFirst)).isTrue();
        assertThat(photoLocked(lockedSecond)).isTrue();
        assertThat(photoLocked(lockedThird)).isTrue();

        // A visible photo leaves: exactly one locked photo, the one locked first, becomes visible.
        assertThat(delete("/v1/photos/" + visible, owner.accessToken(), null).status()).isEqualTo(204);
        assertThat(photoLocked(lockedFirst)).isFalse();
        assertThat(photoRow(lockedFirst).get("lock_expires_at")).isNull();
        assertThat(photoLocked(lockedSecond)).isTrue();
        assertThat(photoLocked(lockedThird)).isTrue();

        // A locked photo leaves: it freed no place under the limit, so nothing else is unlocked.
        assertThat(delete("/v1/photos/" + lockedSecond, friend.accessToken(), null).status()).isEqualTo(204);
        assertThat(photoLocked(lockedThird)).isTrue();

        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(100);
        assertThat(detail.get("lockedCount").asInt()).isEqualTo(1);
        assertThat(detail.get("photoCount").asInt()).isEqualTo(101);
    }

    @Test
    void subscribingTheRoomUnlocksEveryLockedPhotoOfItAndLiftsTheLimit() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String lockedOne = uploadPhoto(friend, gatheringId).get("id").asText();
        String lockedTwo = uploadPhoto(owner, gatheringId).get("id").asText();
        // A locked photo in another room must stay locked.
        Session stranger = newUser("남");
        String otherGatheringId = startLimitedGathering(stranger, createRoom(stranger, "남의 방"));
        seedReadyPhotos(otherGatheringId, stranger, 100);
        String lockedElsewhere = uploadPhoto(stranger, otherGatheringId).get("id").asText();

        subscribe(roomId);

        assertThat(photoLocked(lockedOne)).isFalse();
        assertThat(photoLocked(lockedTwo)).isFalse();
        assertThat(photoRow(lockedOne).get("lock_expires_at")).isNull();
        assertThat(photoLocked(lockedElsewhere)).isTrue();
        // The other member now gets the file addresses.
        assertThat(findInAlbum(owner, gatheringId, lockedOne).get("thumbUrl").isNull()).isFalse();
        assertThat(get("/v1/photos/" + lockedOne + "/original-url", owner.accessToken()).status())
                .isEqualTo(200);

        // And nothing new gets locked.
        assertThat(uploadPhoto(owner, gatheringId).get("locked").asBoolean()).isFalse();
        JsonNode detail = get("/v1/gatherings/" + gatheringId, owner.accessToken()).body();
        assertThat(detail.get("photoLimit").isNull()).isTrue();
        assertThat(detail.get("limitExempt").asBoolean()).isFalse();
        assertThat(detail.get("lockedCount").asInt()).isZero();
        assertThat(detail.get("visibleCount").asInt()).isEqualTo(103);
    }

    @Test
    void databaseRejectsALockWithoutARemovalDate() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> jdbc.sql("UPDATE photos SET locked = true WHERE id = :id")
                                .param("id", UUID.fromString(photoId))
                                .update())
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    private JsonNode findInAlbum(Session viewer, String gatheringId, String photoId) throws Exception {
        String cursor = null;
        do {
            Response page = get(
                    "/v1/gatherings/" + gatheringId + "/photos?limit=100" + (cursor == null ? "" : "&cursor=" + cursor),
                    viewer.accessToken());
            assertThat(page.status()).isEqualTo(200);
            for (JsonNode photo : page.body().get("photos")) {
                if (photo.get("id").asText().equals(photoId)) {
                    return photo;
                }
            }
            cursor = page.body().get("nextCursor").isNull() ? null : page.body().get("nextCursor").asText();
        } while (cursor != null);
        throw new AssertionError("photo " + photoId + " is not in the album");
    }
}
