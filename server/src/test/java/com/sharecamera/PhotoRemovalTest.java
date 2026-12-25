package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.photo.DailyPhotoJobs;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.storage.StorageDeletionJob;
import com.sharecamera.subscription.SubscriptionService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.core.sync.RequestBody;

/**
 * Everything that removes photos or deletes files. Each test states which rows / files
 * must go and, just as important, which must stay.
 */
class PhotoRemovalTest extends IntegrationTest {

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Autowired
    PhotoRemover remover;

    @Autowired
    StorageDeletionJob storageDeletionJob;

    @Autowired
    SubscriptionService subscriptionService;

    @Test
    void onlyTheUploaderCanTakeAPhotoOut() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();

        assertError(delete("/v1/photos/" + photoId, friend.accessToken(), null), 403, "FORBIDDEN");
        assertError(delete("/v1/photos/" + photoId, outsider.accessToken(), null), 403, "FORBIDDEN");
        assertError(delete("/v1/photos/" + UUID.randomUUID(), owner.accessToken(), null), 404, "NOT_FOUND");
        // The remover itself refuses too, whatever its caller checked.
        assertThat(remover.removeByUploader(UUID.fromString(photoId), UUID.fromString(friend.userId()), Instant.now()))
                .isFalse();

        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedDeletions(photoId)).isZero();
        assertThat(get("/v1/gatherings/" + gatheringId + "/photos", friend.accessToken()).body().get("photos"))
                .hasSize(1);
    }

    @Test
    void takingAPhotoOutHidesItForEveryoneAndDeletesItsThreeFilesOnly() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String removedId = uploadPhoto(owner, gatheringId).get("id").asText();
        String keptId = uploadPhoto(owner, gatheringId).get("id").asText();
        put("/v1/photos/" + removedId + "/heart", friend.accessToken(), null);

        assertThat(delete("/v1/photos/" + removedId, owner.accessToken(), null).status()).isEqualTo(204);

        // Gone from everybody's album right away; the row stays with its removal time.
        JsonNode album = get("/v1/gatherings/" + gatheringId + "/photos", friend.accessToken()).body().get("photos");
        assertThat(album).hasSize(1);
        assertThat(album.get(0).get("id").asText()).isEqualTo(keptId);
        assertThat(photoStatus(removedId)).isEqualTo("removed");
        assertThat(photoRow(removedId).get("removed_at")).isNotNull();
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoCount").asInt())
                .isEqualTo(1);
        assertError(get("/v1/photos/" + removedId + "/original-url", friend.accessToken()), 404, "NOT_FOUND");
        assertError(put("/v1/photos/" + removedId + "/heart", friend.accessToken(), null), 404, "NOT_FOUND");
        // Removing again finds nothing.
        assertError(delete("/v1/photos/" + removedId, owner.accessToken(), null), 404, "NOT_FOUND");

        // The files go through the queue: still there until the storage job runs.
        assertThat(queuedDeletions(removedId)).isEqualTo(3);
        assertThat(queuedDeletions(keptId)).isZero();
        assertThat(filesExisting(removedId)).isEqualTo(3);

        storageDeletionJob.deleteDue(Instant.now());

        assertThat(filesExisting(removedId)).isZero();
        assertThat(filesExisting(keptId)).isEqualTo(3);
        assertThat(pendingDeletions(removedId)).isZero();
    }

    @Test
    void storageJobDeletesOnlyQueuedKeysThatAreDue() {
        String due = "test/" + UUID.randomUUID() + "/due";
        String notYetDue = "test/" + UUID.randomUUID() + "/later";
        String alreadyDone = "test/" + UUID.randomUUID() + "/done";
        String notQueued = "test/" + UUID.randomUUID() + "/untouched";
        for (String key : List.of(due, notYetDue, alreadyDone, notQueued)) {
            S3.putObject(b -> b.bucket(BUCKET).key(key), RequestBody.fromString("x"));
        }
        queue(due, "now() - interval '1 minute'", null);
        queue(notYetDue, "now() + interval '1 hour'", null);
        // Marked done earlier (the object was put back by this test): must not be deleted again.
        queue(alreadyDone, "now() - interval '1 day'", "now() - interval '1 day'");

        storageDeletionJob.deleteDue(Instant.now());

        assertThat(objectExists(due)).isFalse();
        assertThat(objectExists(notYetDue)).isTrue();
        assertThat(objectExists(alreadyDone)).isTrue();
        assertThat(objectExists(notQueued)).isTrue();
        assertThat(doneAt(due)).isNotNull();
        assertThat(doneAt(notYetDue)).isNull();

        // A key whose object is already gone is simply marked done.
        String missing = "test/" + UUID.randomUUID() + "/missing";
        queue(missing, "now() - interval '1 minute'", null);
        storageDeletionJob.deleteDue(Instant.now());
        assertThat(doneAt(missing)).isNotNull();
    }

    @Test
    void lockExpiryRemovesOnlyLockedPhotosWhoseTimeIsUp() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startLimitedGathering(owner, createRoom(owner, "우리 방"));
        seedReadyPhotos(gatheringId, owner, 99);
        String visible = uploadPhoto(owner, gatheringId).get("id").asText();
        String lockedExpired = uploadPhoto(owner, gatheringId).get("id").asText();
        String lockedNotYet = uploadPhoto(owner, gatheringId).get("id").asText();
        String lockedExactlyNow = uploadPhoto(owner, gatheringId).get("id").asText();
        Instant now = Instant.now();
        setLockExpiry(lockedExpired, now.minus(Duration.ofMinutes(1)));
        setLockExpiry(lockedNotYet, now.plus(Duration.ofMinutes(1)));
        setLockExpiry(lockedExactlyNow, now.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        // An unlocked photo with a stale date cannot exist (CHECK aside, the job must not key on the date alone).

        int removed = dailyJobs.removeExpiredLockedPhotos(now.truncatedTo(java.time.temporal.ChronoUnit.MICROS));

        assertThat(removed).isGreaterThanOrEqualTo(2);
        assertThat(photoStatus(lockedExpired)).isEqualTo("removed");
        assertThat(photoStatus(lockedExactlyNow)).isEqualTo("removed");
        assertThat(photoStatus(lockedNotYet)).isEqualTo("ready");
        assertThat(photoStatus(visible)).isEqualTo("ready");
        assertThat(queuedDeletions(lockedExpired)).isEqualTo(3);
        assertThat(queuedDeletions(lockedNotYet)).isZero();
        assertThat(queuedDeletions(visible)).isZero();
        // No place under the limit was freed, so the remaining locked photo stays locked.
        assertThat(photoLocked(lockedNotYet)).isTrue();
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("visibleCount").asInt())
                .isEqualTo(100);
    }

    @Test
    void aPhotoUnlockedAfterTheJobFoundItIsNotRemoved() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String locked = uploadPhoto(owner, gatheringId).get("id").asText();
        Instant now = Instant.now();
        setLockExpiry(locked, now.minus(Duration.ofDays(1)));
        assertThat(remover.findExpiredLocked(now)).contains(UUID.fromString(locked));

        // The room subscribes between "find" and "remove".
        subscribe(owner, roomId);

        assertThat(remover.removeExpiredLocked(UUID.fromString(locked), now)).isFalse();
        assertThat(photoStatus(locked)).isEqualTo("ready");
        assertThat(queuedDeletions(locked)).isZero();
        // Also never removed: a visible photo, a pending one, an unknown id.
        String pending = startUpload(owner, gatheringId, newHash(), "camera").body().get("photo").get("id").asText();
        assertThat(remover.removeExpiredLocked(UUID.fromString(pending), now)).isFalse();
        assertThat(remover.removeExpiredLocked(UUID.randomUUID(), now)).isFalse();
        assertThat(photoStatus(pending)).isEqualTo("pending");
    }

    @Test
    void freeRetentionRemovesPhotosOfFreeRoomsThirtyDaysAfterTheGatheringEnded() throws Exception {
        Session owner = newUser("방장");
        // Free room: one gathering past retention, one not yet, one still open.
        String freeRoom = createRoom(owner, "무료 방");
        String pastGathering = startGathering(owner, freeRoom);
        String pastPhoto = uploadPhoto(owner, pastGathering).get("id").asText();
        String pastPending = startUpload(owner, pastGathering, newHash(), "camera").body().get("photo").get("id").asText();
        endGathering(owner, pastGathering);
        String recentGathering = startGathering(owner, freeRoom);
        String recentPhoto = uploadPhoto(owner, recentGathering).get("id").asText();
        endGathering(owner, recentGathering);
        String openGathering = startGathering(owner, freeRoom);
        String openPhoto = uploadPhoto(owner, openGathering).get("id").asText();
        setEndedAgo(pastGathering, "31 days");
        setEndedAgo(recentGathering, "29 days");
        setStartedAgo(openGathering, "40 days");

        // Subscribed room (a member subscribes; it need not be the uploader): old gatherings are kept.
        Session subscriber = newUser("구독자");
        Session roomOwner = newUser("구독 방 방장");
        String activePhoto = oldPhotoInNewRoom(roomOwner);
        join(subscriber, roomOf(activePhoto), roomOwner);
        subscribe(subscriber, roomOf(activePhoto));

        // Room that stopped being subscribed less than 30 days ago: still kept (grace).
        Session other = newUser("다른 구독자");
        String gracePhoto = oldPhotoInNewRoom(other);
        String graceRef = subscribe(other, roomOf(gracePhoto));
        setPeriodEndAgo(graceRef, "2 hours");
        subscriptionService.runTransitions(Instant.now());
        assertThat(subscriptionStatus(other)).isEqualTo("expired");
        assertThat(coverageEndedAt(roomOf(gracePhoto))).isNotNull();
        setCoverageEndedAgo(roomOf(gracePhoto), "29 days");

        // Room that stopped being subscribed more than 30 days ago: the free rules apply again.
        Session third = newUser("만료된 구독자");
        String expiredPhoto = oldPhotoInNewRoom(third);
        String expiredRef = subscribe(third, roomOf(expiredPhoto));
        setPeriodEndAgo(expiredRef, "2 hours");
        subscriptionService.runTransitions(Instant.now());
        setCoverageEndedAgo(roomOf(expiredPhoto), "31 days");

        // Room whose only subscriber left it 31 days ago: the same.
        Session stays = newUser("남은 멤버");
        Session leaver = newUser("나간 구독자");
        String leftPhoto = oldPhotoInNewRoom(stays);
        join(leaver, roomOf(leftPhoto), stays);
        subscribe(leaver, roomOf(leftPhoto));
        assertThat(post("/v1/rooms/" + roomOf(leftPhoto) + "/leave", leaver.accessToken(), null).status()).isEqualTo(204);
        String leftRecentlyPhoto = oldPhotoInNewRoom(stays);
        join(leaver, roomOf(leftRecentlyPhoto), stays);
        assertThat(post("/v1/rooms/" + roomOf(leftRecentlyPhoto) + "/leave", leaver.accessToken(), null).status())
                .isEqualTo(204);
        setCoverageEndedAgo(roomOf(leftPhoto), "31 days");

        dailyJobs.removePhotosPastFreeRetention(Instant.now());

        assertThat(photoStatus(pastPhoto)).isEqualTo("removed");
        assertThat(photoStatus(pastPending)).isEqualTo("removed");
        assertThat(queuedDeletions(pastPhoto)).isEqualTo(3);
        assertThat(photoStatus(expiredPhoto)).isEqualTo("removed");
        assertThat(photoStatus(leftPhoto)).isEqualTo("removed");
        assertThat(photoStatus(leftRecentlyPhoto)).isEqualTo("ready");
        assertThat(photoStatus(recentPhoto)).isEqualTo("ready");
        assertThat(photoStatus(openPhoto)).isEqualTo("ready");
        assertThat(photoStatus(activePhoto)).isEqualTo("ready");
        assertThat(photoStatus(gracePhoto)).isEqualTo("ready");
        assertThat(queuedDeletions(recentPhoto) + queuedDeletions(openPhoto) + queuedDeletions(activePhoto)
                        + queuedDeletions(gracePhoto))
                .isZero();
        assertThat(get("/v1/gatherings/" + pastGathering, owner.accessToken()).body().get("photoCount").asInt())
                .isZero();
        // The gathering itself stays in the list.
        assertThat(get("/v1/rooms/" + freeRoom + "/gatherings", owner.accessToken()).body().get("gatherings"))
                .hasSize(3);
    }

    @Test
    void aRoomSubscribedAfterTheJobFoundItsGatheringKeepsItsPhotos() throws Exception {
        Session owner = newUser("방장");
        String photoId = oldPhotoInNewRoom(owner);
        UUID gatheringId = (UUID) photoRow(photoId).get("gathering_id");
        Instant now = Instant.now();
        assertThat(remover.findGatheringsPastFreeRetention(now)).contains(gatheringId);

        subscribe(owner, roomOf(photoId));

        assertThat(remover.removeGatheringPastFreeRetention(gatheringId, now)).isZero();
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedDeletions(photoId)).isZero();
    }

    @Test
    void pendingCleanupDeletesOnlyRowsPendingLongerThanSevenDays() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String stalePending = uploadFilesOnly(owner, gatheringId);
        String freshPending = uploadFilesOnly(owner, gatheringId);
        String oldReady = uploadPhoto(owner, gatheringId).get("id").asText();
        setCreatedAgo(stalePending, "8 days");
        setCreatedAgo(freshPending, "6 days");
        setCreatedAgo(oldReady, "30 days");
        Map<String, Object> staleRow = photoRow(stalePending);

        int deleted = remover.deleteStalePending(Instant.now());

        assertThat(deleted).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM photos WHERE id = :id")
                        .param("id", UUID.fromString(stalePending))
                        .query(Integer.class)
                        .single())
                .isZero();
        // Whatever had been uploaded for it is queued for deletion.
        assertThat(jdbc.sql("SELECT count(*) FROM storage_deletions WHERE object_key IN (:keys)")
                        .param("keys", List.of(staleRow.get("original_key"), staleRow.get("thumb_key"), staleRow.get("preview_key")))
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
        assertThat(photoStatus(freshPending)).isEqualTo("pending");
        assertThat(photoStatus(oldReady)).isEqualTo("ready");
        assertThat(queuedDeletions(freshPending) + queuedDeletions(oldReady)).isZero();
        // The stale upload can no longer be completed.
        assertError(post("/v1/photos/" + stalePending + "/complete", owner.accessToken(), null), 404, "NOT_FOUND");
    }

    @Test
    void withdrawingTakesOutEveryPhotoTheUserUploadedAndNobodyElses() throws Exception {
        Session owner = newUser("방장");
        Session leaver = newUser("탈퇴자");
        String roomId = createRoom(owner, "우리 방");
        join(leaver, roomId, owner);
        String firstGathering = startGathering(owner, roomId);
        String leaversFirst = uploadPhoto(leaver, firstGathering).get("id").asText();
        String ownersFirst = uploadPhoto(owner, firstGathering).get("id").asText();
        endGathering(owner, firstGathering);
        String secondGathering = startGathering(owner, roomId);
        seedReadyPhotos(secondGathering, owner, 99);
        String leaversVisible = uploadPhoto(leaver, secondGathering).get("id").asText();
        String ownersLocked = uploadPhoto(owner, secondGathering).get("id").asText();
        String leaversPending = uploadFilesOnly(leaver, secondGathering);
        assertThat(photoLocked(ownersLocked)).isTrue();

        assertThat(delete("/v1/me", leaver.accessToken(), null).status()).isEqualTo(204);

        for (String photoId : List.of(leaversFirst, leaversVisible, leaversPending)) {
            assertThat(photoStatus(photoId)).isEqualTo("removed");
            assertThat(queuedDeletions(photoId)).isEqualTo(3);
        }
        assertThat(photoStatus(ownersFirst)).isEqualTo("ready");
        assertThat(queuedDeletions(ownersFirst)).isZero();
        // The place the withdrawn user's photo freed goes to the oldest locked photo.
        assertThat(photoStatus(ownersLocked)).isEqualTo("ready");
        assertThat(photoLocked(ownersLocked)).isFalse();
        assertThat(get("/v1/gatherings/" + firstGathering + "/photos", owner.accessToken()).body().get("photos"))
                .hasSize(1);
        assertThat(get("/v1/gatherings/" + secondGathering, owner.accessToken()).body().get("photoCount").asInt())
                .isEqualTo(100);
    }

    @Test
    void leavingARoomKeepsTheUploadedPhotos() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(friend, gatheringId).get("id").asText();

        assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status())
                .isEqualTo(204);

        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedDeletions(photoId)).isZero();
        assertThat(get("/v1/gatherings/" + gatheringId + "/photos", owner.accessToken()).body().get("photos"))
                .hasSize(1);
        // Their own photo is still theirs to take out.
        assertThat(delete("/v1/photos/" + photoId, friend.accessToken(), null).status()).isEqualTo(204);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
    }

    /** A ready photo in a closed gathering that ended 31 days ago, in a fresh room. */
    private String oldPhotoInNewRoom(Session owner) throws Exception {
        String gatheringId = startGathering(owner, createRoom(owner, "오래된 방"));
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        endGathering(owner, gatheringId);
        setEndedAgo(gatheringId, "31 days");
        return photoId;
    }

    private String roomOf(String photoId) {
        return photoRow(photoId).get("room_id").toString();
    }

    private int filesExisting(String photoId) {
        Map<String, Object> row = photoRow(photoId);
        int existing = 0;
        for (String column : List.of("original_key", "thumb_key", "preview_key")) {
            if (objectExists((String) row.get(column))) {
                existing++;
            }
        }
        return existing;
    }

    private int pendingDeletions(String photoId) {
        Map<String, Object> row = photoRow(photoId);
        return jdbc.sql("SELECT count(*) FROM storage_deletions WHERE done_at IS NULL AND object_key IN (:keys)")
                .param("keys", List.of(row.get("original_key"), row.get("thumb_key"), row.get("preview_key")))
                .query(Integer.class)
                .single();
    }

    private void queue(String key, String dueAtSql, String doneAtSql) {
        jdbc.sql("INSERT INTO storage_deletions (id, object_key, reason, due_at, done_at, created_at) VALUES (:id, :key, 'test', "
                        + dueAtSql + ", " + (doneAtSql == null ? "NULL" : doneAtSql) + ", now())")
                .param("id", UuidV7.generate())
                .param("key", key)
                .update();
    }

    private Object doneAt(String key) {
        return jdbc.sql("SELECT done_at FROM storage_deletions WHERE object_key = :key")
                .param("key", key)
                .query()
                .singleRow()
                .get("done_at");
    }

    private void setLockExpiry(String photoId, Instant at) {
        jdbc.sql("UPDATE photos SET lock_expires_at = :at WHERE id = :id")
                .param("at", at.atOffset(java.time.ZoneOffset.UTC))
                .param("id", UUID.fromString(photoId))
                .update();
    }

    private void setEndedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '60 days', ended_at = now() - interval '"
                        + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private void setStartedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private void setCreatedAgo(String photoId, String ago) {
        jdbc.sql("UPDATE photos SET created_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(photoId))
                .update();
    }
}
