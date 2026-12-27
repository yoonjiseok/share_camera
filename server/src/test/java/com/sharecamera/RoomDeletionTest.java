package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.gathering.GatheringService;
import com.sharecamera.photo.DailyPhotoJobs;
import com.sharecamera.room.RoomDeletionJob;
import com.sharecamera.storage.StorageDeletionJob;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;

/**
 * "Delete a room": only its creator, never while it is subscribed; every photo of it goes, and
 * nothing of any other room. Batches are tiny here so that several are needed.
 */
class RoomDeletionTest extends HardeningSupport {

    private static final int PART = 5 * 1024 * 1024;

    @DynamicPropertySource
    static void deletionProperties(DynamicPropertyRegistry registry) {
        registry.add("app.moderation.removal-batch-size", () -> 2);
        registry.add("app.video.part-size", () -> PART);
    }

    @Autowired
    RoomDeletionJob sweep;

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Autowired
    GatheringService gatherings;

    @Autowired
    StorageDeletionJob deletionJob;

    private record Room(Session owner, Session guest, String id, String gatheringId) {}

    private Room room() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "지울 방");
        Session guest = newGuest("하객", roomId, owner);
        return new Room(owner, guest, roomId, startGathering(owner, roomId));
    }

    private Room prepaidRoom() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(0));
        Session guest = newGuest("하객", roomId, owner);
        return new Room(owner, guest, roomId, eventGathering(roomId));
    }

    private Response deleteRoom(Session who, String roomId) throws Exception {
        return delete("/v1/rooms/" + roomId, who.accessToken(), null);
    }

    private String upload(Session who, String gatheringId) throws Exception {
        return uploadPhoto(who, gatheringId).get("id").asText();
    }

    private List<String> keys(String photoId) {
        Map<String, Object> row = photoRow(photoId);
        return List.of(
                (String) row.get("original_key"), (String) row.get("thumb_key"), (String) row.get("preview_key"));
    }

    private void assertUntouchedRoom(String roomId) {
        assertThat(count("SELECT count(*) FROM rooms WHERE id = :id AND deleted_at IS NULL", roomId))
                .isEqualTo(1);
    }

    private int count(String sql, String id) {
        return jdbc.sql(sql).param("id", uuid(id)).query(Integer.class).single();
    }

    private int livePhotos(String roomId) {
        return count("SELECT count(*) FROM photos WHERE room_id = :id AND status <> 'removed'", roomId);
    }

    private int openGatherings(String roomId) {
        return count("SELECT count(*) FROM gatherings WHERE room_id = :id AND status = 'open'", roomId);
    }

    private int usableInvites(String roomId) {
        return count("SELECT count(*) FROM invites WHERE room_id = :id AND revoked_at IS NULL", roomId);
    }

    /** What a crash right after the room was marked leaves behind. */
    private void markDeleted(String roomId) {
        jdbc.sql("UPDATE rooms SET deleted_at = now() WHERE id = :id")
                .param("id", uuid(roomId))
                .update();
    }

    private void deleteDueFiles() {
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
    }

    // ---- who may

    @Test
    void onlyTheCreatorDeletes() throws Exception {
        Room room = room();
        String photoId = upload(room.guest(), room.gatheringId());
        Session stranger = newUser("남");

        assertError(deleteRoom(room.guest(), room.id()), 403, "FORBIDDEN");
        assertError(deleteRoom(stranger, room.id()), 403, "FORBIDDEN");
        assertError(deleteRoom(stranger, UUID.randomUUID().toString()), 404, "NOT_FOUND");
        assertThat(delete("/v1/rooms/" + room.id(), null, null).status()).isEqualTo(401);

        assertUntouchedRoom(room.id());
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedDeletions(photoId)).isZero();
        assertThat(usableInvites(room.id())).isEqualTo(1);
    }

    @Test
    void aCreatorWhoLeftTheRoomCannotDeleteIt() throws Exception {
        Room room = room();
        assertThat(post("/v1/rooms/" + room.id() + "/leave", room.owner().accessToken(), null)
                        .status())
                .isEqualTo(204);

        assertError(deleteRoom(room.owner(), room.id()), 403, "FORBIDDEN");
        assertUntouchedRoom(room.id());
    }

    @Test
    void aSubscribedRoomIsNotDeletedUntilTheSubscriptionEnded() throws Exception {
        Room room = room();
        String photoId = upload(room.owner(), room.gatheringId());
        subscribe(room.id());

        Response refused = deleteRoom(room.owner(), room.id());
        assertError(refused, 409, "SUBSCRIPTION_ACTIVE");
        assertThat(refused.body().get("message").asText())
                .isEqualTo("구독 중인 방은 지울 수 없어요. 구독을 먼저 해지해 주세요.");

        // Cancelled, the period not over.
        assertThat(post("/v1/rooms/" + room.id() + "/subscription/cancel", room.owner().accessToken(), null)
                        .status())
                .isEqualTo(200);
        assertError(deleteRoom(room.owner(), room.id()), 409, "SUBSCRIPTION_ACTIVE");
        assertUntouchedRoom(room.id());
        assertThat(photoStatus(photoId)).isEqualTo("ready");

        expireSubscription(room.id());
        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
    }

    // ---- what goes

    @Test
    void everyPhotoOfTheRoomIsRemovedLikeACreatorsRemoval() throws Exception {
        Room room = room();
        String first = upload(room.owner(), room.gatheringId());
        endGathering(room.owner(), room.gatheringId());
        aDayPasses(room.id());
        String second = startGathering(room.owner(), room.id());
        seedReadyPhotos(second, room.owner(), 100);
        String locked = upload(room.guest(), second);
        assertThat(photoLocked(locked)).isTrue();
        String pending = uploadFilesOnly(room.guest(), second);
        List<String> files = new ArrayList<>(keys(first));
        files.addAll(keys(locked));
        files.addAll(keys(pending));

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        assertThat(livePhotos(room.id())).isZero();
        for (String photoId : List.of(first, locked, pending)) {
            Map<String, Object> row = photoRow(photoId);
            assertThat(row.get("status")).isEqualTo("removed");
            assertThat(row.get("removed_by")).isEqualTo(uuid(room.owner().userId()));
            assertThat(row.get("removed_at")).isNotNull();
            assertThat(row.get("locked")).isEqualTo(false);
            assertThat(row.get("lock_expires_at")).isNull();
        }
        assertThat(queuedDeletions(first)).isEqualTo(3);
        assertThat(queuedDeletions(locked)).isEqualTo(3);
        // The staged files of the unfinished one.
        assertThat(queuedDeletions(pending)).isEqualTo(3);
        assertThat(count(
                        "SELECT count(*) FROM storage_deletions d JOIN photos p ON d.object_key = p.original_key"
                                + " WHERE p.room_id = :id AND d.reason = 'creator_removed'",
                        room.id()))
                .isEqualTo(103);
        assertThat(openGatherings(room.id())).isZero();
        assertThat(count("SELECT COALESCE(sum(photo_count), 0) FROM gatherings WHERE room_id = :id", room.id()))
                .isZero();
        assertThat(usableInvites(room.id())).isZero();
        assertThat(count("SELECT count(*) FROM rooms WHERE id = :id AND deleted_at IS NOT NULL", room.id()))
                .isEqualTo(1);
        // History stays.
        assertThat(count("SELECT count(*) FROM room_members WHERE room_id = :id AND left_at IS NULL", room.id()))
                .isEqualTo(2);

        deleteDueFiles();
        assertThat(files).allSatisfy(key -> assertThat(objectExists(key)).isFalse());
    }

    @Test
    void anotherRoomOfTheSameCreatorIsNotTouched() throws Exception {
        Room room = room();
        upload(room.owner(), room.gatheringId());
        String other = createRoom(room.owner(), "남길 방");
        join(room.guest(), other, room.owner());
        String otherGathering = startGathering(room.owner(), other);
        String ready = upload(room.owner(), otherGathering);
        String theirs = upload(room.guest(), otherGathering);
        String pending = uploadFilesOnly(room.guest(), otherGathering);
        String code = createInvite(room.owner(), other);

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);
        sweep.run();
        deleteDueFiles();

        assertUntouchedRoom(other);
        assertThat(photoStatus(ready)).isEqualTo("ready");
        assertThat(photoStatus(theirs)).isEqualTo("ready");
        assertThat(photoStatus(pending)).isEqualTo("pending");
        for (String photoId : List.of(ready, theirs, pending)) {
            assertThat(queuedDeletions(photoId)).isZero();
            assertThat(keys(photoId)).allSatisfy(key -> assertThat(objectExists(key)).isTrue());
        }
        assertThat(openGatherings(other)).isEqualTo(1);
        assertThat(get("/v1/invites/" + code, null).body().get("valid").asBoolean()).isTrue();
        assertThat(get("/v1/gatherings/" + otherGathering + "/photos", room.guest().accessToken())
                        .body()
                        .get("photos"))
                .hasSize(2);
    }

    @Test
    void aPendingVideoLosesItsMultipartUpload() throws Exception {
        Room room = prepaidRoom();
        Response started = post(
                "/v1/gatherings/" + room.gatheringId() + "/videos",
                room.guest().accessToken(),
                videoRequest(newHash()));
        assertThat(started.status()).isEqualTo(200);
        String photoId = started.body().get("photo").get("id").asText();
        JsonNode part = post(
                        "/v1/photos/" + photoId + "/parts",
                        room.guest().accessToken(),
                        Map.of("partNumbers", List.of(1)))
                .body()
                .get("parts")
                .get(0);
        assertThat(HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(URI.create(part.get("url").asText()))
                                        .PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[1000]))
                                        .build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode())
                .isEqualTo(200);
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        assertThat(photoStatus(photoId)).isEqualTo("removed");
        assertThat(jdbc.sql("SELECT count(*) FROM storage_deletions WHERE object_key = :key AND upload_id = :upload"
                                + " AND reason = 'creator_removed'")
                        .param("key", key)
                        .param("upload", uploadId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        deleteDueFiles();
        assertThatThrownBy(() -> S3.listParts(b -> b.bucket(BUCKET).key(key).uploadId(uploadId)))
                .isInstanceOf(NoSuchUploadException.class);
        assertError(post("/v1/photos/" + photoId + "/complete", room.guest().accessToken(), null), 410, "ROOM_DELETED");
    }

    @Test
    void aPrepaidRoomIsDeletedAndItsPaymentStaysAsItWas() throws Exception {
        Room room = prepaidRoom();
        upload(room.guest(), room.gatheringId());
        Map<String, Object> before = payment(room.id());
        assertThat(myPayments(room.owner()).get(0).get("roomDeleted").asBoolean())
                .isFalse();

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        assertThat(payment(room.id())).isEqualTo(before);
        JsonNode listed = myPayments(room.owner()).get(0);
        assertThat(listed.get("roomDeleted").asBoolean()).isTrue();
        assertThat(listed.get("roomName").asText()).isEqualTo("결혼식");
        assertThat(listed.get("status").asText()).isEqualTo("paid");
        assertThat(listed.get("refundable").asBoolean()).isFalse();
        // Nothing can be bought for it any more.
        assertThatThrownBy(() -> subscribe(room.id())).isInstanceOf(ApiException.class);
        assertThat(count("SELECT count(*) FROM subscriptions WHERE room_id = :id", room.id()))
                .isZero();
    }

    private Map<String, Object> payment(String roomId) {
        return jdbc.sql("SELECT * FROM payments WHERE room_id = :id")
                .param("id", uuid(roomId))
                .query()
                .singleRow();
    }

    private JsonNode myPayments(Session payer) throws Exception {
        return get("/v1/me/payments", payer.accessToken()).body().get("payments");
    }

    // ---- afterwards

    @Test
    void membersAreToldTheRoomWasDeletedOnEveryEndpoint() throws Exception {
        Room room = prepaidRoom();
        String mine = upload(room.guest(), room.gatheringId());
        String owners = upload(room.owner(), room.gatheringId());

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        for (Session member : List.of(room.guest(), room.owner())) {
            for (Call call : calls(room, mine, owners)) {
                Response response = call(call.method(), call.path(), member.accessToken(), call.body());
                // Deleting again is the creator's harmless repeat, tested on its own.
                assertThat(response.status()).as(call.toString()).isEqualTo(410);
                assertThat(response.body().get("code").asText()).as(call.toString()).isEqualTo("ROOM_DELETED");
                assertThat(response.body().get("message").asText()).isEqualTo("방 만든 사람이 지운 방이에요.");
            }
        }
        assertError(deleteRoom(room.guest(), room.id()), 410, "ROOM_DELETED");
        assertThat(usableInvites(room.id())).isZero();
        assertThat(livePhotos(room.id())).isZero();
    }

    @Test
    void whoWasNoMemberAtTheDeletionLearnsNothing() throws Exception {
        Room room = prepaidRoom();
        String photoId = upload(room.guest(), room.gatheringId());
        Session left = newGuest("나간이", room.id(), room.owner());
        assertThat(post("/v1/rooms/" + room.id() + "/leave", left.accessToken(), null)
                        .status())
                .isEqualTo(204);
        Session kicked = newGuest("내보낸이", room.id(), room.owner());
        assertThat(post("/v1/rooms/" + room.id() + "/members/" + kicked.userId() + "/kick",
                        room.owner().accessToken(), Map.of("removePhotos", false))
                        .status())
                .isEqualTo(200);
        Session stranger = newUser("남");

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        for (Session outsider : List.of(stranger, left, kicked)) {
            for (Call call : calls(room, photoId, photoId)) {
                Response response = call(call.method(), call.path(), outsider.accessToken(), call.body());
                assertThat(response.status()).as(call.toString()).isIn(403, 404);
                assertThat(response.body().get("code").asText())
                        .as(call.toString())
                        .isIn("FORBIDDEN", "NOT_FOUND");
            }
            assertError(get("/v1/rooms/" + room.id(), outsider.accessToken()), 403, "FORBIDDEN");
            assertError(deleteRoom(outsider, room.id()), 403, "FORBIDDEN");
        }
    }

    private record Call(org.springframework.http.HttpMethod method, String path, Object body) {}

    /** Every endpoint under a room, its gatherings and its photos. */
    private List<Call> calls(Room room, String photoId, String otherPhotoId) {
        var get = org.springframework.http.HttpMethod.GET;
        var post = org.springframework.http.HttpMethod.POST;
        var put = org.springframework.http.HttpMethod.PUT;
        var patch = org.springframework.http.HttpMethod.PATCH;
        var remove = org.springframework.http.HttpMethod.DELETE;
        String r = "/v1/rooms/" + room.id();
        String g = "/v1/gatherings/" + room.gatheringId();
        String p = "/v1/photos/" + photoId;
        String member = r + "/members/" + room.guest().userId();
        return List.of(
                new Call(get, r, null),
                new Call(patch, r, Map.of("name", "새 이름")),
                new Call(get, r + "/members", null),
                new Call(post, r + "/leave", null),
                new Call(post, r + "/photos/remove", Map.of("photoIds", List.of(photoId))),
                new Call(post, member + "/photos/remove", null),
                new Call(post, member + "/kick", Map.of("removePhotos", true)),
                new Call(remove, member + "/kick", null),
                new Call(get, r + "/kicked", null),
                new Call(post, r + "/subscription/cancel", null),
                new Call(put, r + "/event-date", Map.of("eventDate", seoulDay(1).toString())),
                new Call(get, r + "/invite", null),
                new Call(post, r + "/invites", null),
                new Call(post, r + "/gatherings", Map.of()),
                new Call(get, r + "/gatherings", null),
                new Call(get, g, null),
                new Call(post, g + "/end", null),
                new Call(get, g + "/photos", null),
                new Call(post, g + "/photos", uploadRequest(newHash(), "camera")),
                new Call(post, g + "/videos", videoRequest(newHash())),
                new Call(post, p + "/complete", null),
                new Call(post, p + "/parts", Map.of("partNumbers", List.of(1))),
                new Call(get, p + "/parts", null),
                new Call(get, p + "/original-url", null),
                new Call(get, p + "/playback-url", null),
                new Call(put, p + "/heart", null),
                new Call(remove, p + "/heart", null),
                new Call(remove, p, null),
                new Call(remove, "/v1/photos/" + otherPhotoId, null),
                new Call(post, "/v1/reports", Map.of("photoId", photoId, "reason", "신고")));
    }

    private static Map<String, Object> videoRequest(String hash) {
        return Map.ofEntries(
                Map.entry("contentHash", hash),
                Map.entry("byteSize", 1000),
                Map.entry("mimeType", "video/mp4"),
                Map.entry("durationMs", 12_000),
                Map.entry("width", 1920),
                Map.entry("height", 1080),
                Map.entry("takenAt", "2026-12-24T10:15:30Z"),
                Map.entry("source", "picker"),
                Map.entry("thumbByteSize", 8),
                Map.entry("previewByteSize", 10));
    }

    @Test
    void theRoomIsGoneFromListsAndItsInviteIsDead() throws Exception {
        Room room = room();
        String other = createRoom(room.owner(), "남길 방");
        String code = createInvite(room.owner(), room.id());

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        JsonNode rooms = get("/v1/rooms", room.owner().accessToken()).body().get("rooms");
        assertThat(rooms).hasSize(1);
        assertThat(rooms.get(0).get("id").asText()).isEqualTo(other);
        assertThat(get("/v1/rooms", room.guest().accessToken()).body().get("rooms"))
                .isEmpty();

        Response preview = get("/v1/invites/" + code, null);
        assertThat(preview.status()).isEqualTo(200);
        assertThat(preview.body().get("valid").asBoolean()).isFalse();
        assertThat(preview.body().get("roomName").isNull()).isTrue();
        assertThat(preview.body().get("memberCount").isNull()).isTrue();
        assertError(asResponse(joinRequest(code, "새사람")), 410, "INVITE_INVALID");
        for (Session who : List.of(newUser("남"), room.guest())) {
            assertError(post("/v1/invites/" + code + "/accept", who.accessToken(), null), 410, "INVITE_INVALID");
        }
    }

    @Test
    void anUploadFinishingAfterTheDeletionIsRefusedAndItsFilesGo() throws Exception {
        Room room = room();
        String photoId = uploadFilesOnly(room.guest(), room.gatheringId());
        List<String> staged = keys(photoId);

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        assertError(post("/v1/photos/" + photoId + "/complete", room.guest().accessToken(), null), 410, "ROOM_DELETED");
        assertThat(photoStatus(photoId)).isEqualTo("removed");
        deleteDueFiles();
        assertThat(staged).allSatisfy(key -> assertThat(objectExists(key)).isFalse());
    }

    @Test
    void anUploadStartPastTheMemberCheckStillMakesNothing() throws Exception {
        Room room = room();

        Response started = whileLocked(
                "SELECT id FROM users WHERE id = :id FOR UPDATE",
                uuid(room.guest().userId()),
                () -> startUpload(room.guest(), room.gatheringId(), newHash(), "camera"),
                () -> markDeleted(room.id()));

        assertError(started, 410, "ROOM_DELETED");
        assertThat(count("SELECT count(*) FROM photos WHERE room_id = :id", room.id()))
                .isZero();
    }

    @Test
    void aDeletionWaitsForTheCompletionUnderWayAndTakesThatPhotoToo() throws Exception {
        Room room = room();
        String photoId = uploadFilesOnly(room.guest(), room.gatheringId());

        Response deleted = whileLocked(
                "SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE",
                uuid(room.id()),
                () -> deleteRoom(room.owner(), room.id()),
                () -> jdbc.sql("UPDATE photos SET status = 'ready', uploaded_at = now() WHERE id = :id")
                        .param("id", uuid(photoId))
                        .update());

        assertThat(deleted.status()).isEqualTo(204);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
    }

    // ---- repeats, crashes, jobs

    @Test
    void deletingAgainChangesNothing() throws Exception {
        Room room = room();
        String photoId = upload(room.owner(), room.gatheringId());
        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);
        Object deletedAt = roomRow(room.id()).get("deleted_at");
        Map<String, Object> photo = photoRow(photoId);

        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);
        sweep.run();

        assertThat(roomRow(room.id()).get("deleted_at")).isEqualTo(deletedAt);
        assertThat(photoRow(photoId)).isEqualTo(photo);
        assertThat(queuedDeletions(photoId)).isEqualTo(3);
    }

    private Map<String, Object> roomRow(String roomId) {
        return jdbc.sql("SELECT * FROM rooms WHERE id = :id")
                .param("id", uuid(roomId))
                .query()
                .singleRow();
    }

    @Test
    void aDeletionCutOffIsFinishedByARetryOrTheSweep() throws Exception {
        Room retried = room();
        seedReadyPhotos(retried.gatheringId(), retried.owner(), 5);
        markDeleted(retried.id());
        assertThat(deleteRoom(retried.owner(), retried.id()).status()).isEqualTo(204);
        assertThat(livePhotos(retried.id())).isZero();
        assertThat(openGatherings(retried.id())).isZero();

        Room swept = room();
        seedReadyPhotos(swept.gatheringId(), swept.owner(), 5);
        markDeleted(swept.id());
        sweep.run();
        assertThat(livePhotos(swept.id())).isZero();
        assertThat(openGatherings(swept.id())).isZero();
        assertThat(count(
                        "SELECT count(*) FROM photos WHERE room_id = :id AND removed_by IS NOT NULL", swept.id()))
                .isEqualTo(5);
    }

    @Test
    void theSweepLeavesLiveRoomsAlone() throws Exception {
        Room room = room();
        String photoId = upload(room.owner(), room.gatheringId());

        sweep.run();

        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(openGatherings(room.id())).isEqualTo(1);
    }

    @Test
    void theOtherJobsSkipADeletedRoom() throws Exception {
        Room free = room();
        seedReadyPhotos(free.gatheringId(), free.owner(), 3);
        jdbc.sql("UPDATE photos SET locked = true, lock_expires_at = now() - interval '1 day' WHERE room_id = :id")
                .param("id", uuid(free.id()))
                .update();
        markDeleted(free.id());
        Room prepaid = prepaidRoom();
        seedReadyPhotos(prepaid.gatheringId(), prepaid.owner(), 3);
        markDeleted(prepaid.id());
        Instant later = Db.now().plus(Duration.ofDays(400));

        dailyJobs.removeExpiredLockedPhotos(Db.now());
        gatherings.closeInactive(later);
        gatherings.closeFinishedEvents(later);
        assertThat(openGatherings(free.id())).isEqualTo(1);
        assertThat(openGatherings(prepaid.id())).isEqualTo(1);

        jdbc.sql("UPDATE gatherings SET status = 'closed', ended_at = now() WHERE room_id = :id")
                .param("id", uuid(free.id()))
                .update();
        jdbc.sql("UPDATE photos SET locked = false, lock_expires_at = NULL WHERE room_id = :id")
                .param("id", uuid(free.id()))
                .update();
        dailyJobs.removePhotosPastFreeRetention(later);
        dailyJobs.removePhotosPastKeepUntil(later);
        planService.expireEndedSubscriptions(later);

        assertThat(livePhotos(free.id())).isEqualTo(3);
        assertThat(livePhotos(prepaid.id())).isEqualTo(3);
    }

    @Test
    void theCreatorAndAMemberCanStillWithdraw() throws Exception {
        Room room = room();
        upload(room.guest(), room.gatheringId());
        assertThat(deleteRoom(room.owner(), room.id()).status()).isEqualTo(204);

        assertThat(delete("/v1/me", room.guest().accessToken(), null).status()).isEqualTo(204);
        assertThat(delete("/v1/me", room.owner().accessToken(), null).status()).isEqualTo(204);
    }
}
