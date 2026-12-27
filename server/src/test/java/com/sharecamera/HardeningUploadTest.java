package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.photo.DailyPhotoJobs;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.core.sync.RequestBody;

/** Upload addresses, the upload window, withdrawal races and locked-photo retention. */
class HardeningUploadTest extends HardeningSupport {

    private static final String LOCK_USER = "SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE";
    private static final String LOCK_ROOM = "SELECT id FROM rooms WHERE id = :id FOR UPDATE";

    @Autowired
    DailyPhotoJobs dailyJobs;

    // ---- upload addresses

    @Test
    void anUploadAddressOnlyTakesTheDeclaredSizeAndType() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        JsonNode uploads =
                startUpload(owner, gatheringId, newHash(), "picker").body().get("uploads");

        for (String field : List.of("originalUrl", "thumbUrl", "previewUrl")) {
            String url = uploads.get(field).asText();
            assertThat(httpPut(url, new byte[5000])).isEqualTo(403);
            assertThat(put(url, "image/svg+xml", bytes(field))).isEqualTo(403);
            assertThat(put(url, "image/jpeg", bytes(field))).isEqualTo(200);
        }
    }

    @Test
    void onlyAllowedTypesAndSizesCanBeStarted() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));

        for (Map.Entry<String, Object> bad : List.<Map.Entry<String, Object>>of(
                Map.entry("mimeType", "image/svg+xml"),
                Map.entry("mimeType", "image/gif"),
                Map.entry("thumbMimeType", "image/png"),
                Map.entry("previewMimeType", "image/svg+xml"),
                Map.entry("byteSize", 52_428_801L),
                Map.entry("thumbByteSize", 1_048_577),
                Map.entry("previewByteSize", 5_242_881),
                Map.entry("thumbByteSize", 0))) {
            Map<String, Object> request = new HashMap<>(uploadRequest(newHash(), "camera"));
            request.put(bad.getKey(), bad.getValue());
            assertError(post(path(gatheringId), owner.accessToken(), request), 400, "VALIDATION");
        }
        for (String required : List.of("thumbByteSize", "previewByteSize")) {
            Map<String, Object> request = new HashMap<>(uploadRequest(newHash(), "camera"));
            request.remove(required);
            assertError(post(path(gatheringId), owner.accessToken(), request), 400, "VALIDATION");
        }
        for (String type : List.of("image/jpeg", "image/heic", "image/heif", "image/png", "image/webp")) {
            Map<String, Object> request = new HashMap<>(uploadRequest(newHash(), "camera"));
            request.put("mimeType", type);
            request.put("thumbMimeType", "image/webp");
            assertThat(post(path(gatheringId), owner.accessToken(), request).status()).isEqualTo(200);
        }
    }

    @Test
    void theOldAddressCannotReplaceACompletedPhoto() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        Response started = startUpload(owner, gatheringId, newHash(), "camera");
        JsonNode uploads = started.body().get("uploads");
        putFiles(uploads);
        String photoId = started.body().get("photo").get("id").asText();
        JsonNode photo = post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null).body();

        // The same size and type, other content: the signature still accepts it.
        for (String field : List.of("originalUrl", "thumbUrl", "previewUrl")) {
            httpPut(uploads.get(field).asText(), bytes("X".repeat(field.length())));
        }

        String original = get("/v1/photos/" + photoId + "/original-url", owner.accessToken())
                .body()
                .get("url")
                .asText();
        assertThat(httpGet(original).body()).isEqualTo("originalUrl");
        assertThat(httpGet(photo.get("thumbUrl").asText()).body()).isEqualTo("thumbUrl");
        assertThat(httpGet(photo.get("previewUrl").asText()).body()).isEqualTo("previewUrl");
        // What the late upload left behind is queued, and not before the address has expired.
        assertThat(jdbc.sql("""
                                SELECT count(*) FROM storage_deletions
                                 WHERE object_key LIKE '%' || :id || '%' AND done_at IS NULL
                                   AND due_at > now() + interval '59 minutes'
                                """)
                        .param("id", photoId)
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
    }

    @Test
    void aFileThatIsNotWhatWasDeclaredIsRefusedAtCompletion() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        for (boolean wrongType : new boolean[] {false, true}) {
            String photoId = uploadFilesOnly(owner, gatheringId);
            String key = (String) photoRow(photoId).get("thumb_key");
            // Put there behind the address's back.
            S3.putObject(
                    b -> b.bucket(BUCKET).key(key).contentType(wrongType ? "image/svg+xml" : "image/jpeg"),
                    RequestBody.fromString(wrongType ? "thumbUrl" : "much too long"));

            assertError(post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null), 400, "VALIDATION");

            assertThat(photoStatus(photoId)).isEqualTo("removed");
            assertThat(queuedDeletions(photoId)).isEqualTo(3);
        }
    }

    @Test
    void filesOfAPendingRowAreNotDeletedWhileTheAddressStillWorks() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String pending = uploadFilesOnly(owner, gatheringId);

        assertThat(delete("/v1/photos/" + pending, owner.accessToken(), null).status()).isEqualTo(204);

        Map<String, Object> row = photoRow(pending);
        assertThat(jdbc.sql("""
                                SELECT count(*) FROM storage_deletions
                                 WHERE object_key IN (:keys) AND due_at > now() + interval '59 minutes'
                                """)
                        .param("keys", List.of(row.get("original_key"), row.get("thumb_key"), row.get("preview_key")))
                        .query(Integer.class)
                        .single())
                .isEqualTo(3);
    }

    // ---- the upload window

    @Test
    void aStartedUploadFollowsTheSameWindowAsANewOne() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String pending = uploadFilesOnly(owner, gatheringId);
        String hash = (String) photoRow(pending).get("content_hash");
        endGathering(owner, gatheringId);
        endedAgo(gatheringId, "25 hours");

        assertError(startUpload(owner, gatheringId, hash, "camera"), 409, "GATHERING_CLOSED");
        assertError(post("/v1/photos/" + pending + "/complete", owner.accessToken(), null), 409, "GATHERING_CLOSED");
        assertThat(photoStatus(pending)).isEqualTo("pending");
    }

    @Test
    void anUploadStartedBeforePrepayingStillGoesIntoTheEarlierGathering() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String earlier = startGathering(owner, roomId);
        String pending = uploadFilesOnly(owner, earlier);
        String hash = (String) photoRow(pending).get("content_hash");
        prepay(roomId, "small", seoulDay(0));

        assertThat(startUpload(owner, earlier, hash, "camera").status()).isEqualTo(200);
        assertThat(post("/v1/photos/" + pending + "/complete", owner.accessToken(), null).status()).isEqualTo(200);
        assertThat(photoStatus(pending)).isEqualTo("ready");
    }

    @Test
    void theWindowIsCheckedAgainUnderTheLock() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startGathering(owner, roomId);
        String pending = uploadFilesOnly(owner, gatheringId);

        Response free = whileLocked(
                LOCK_ROOM,
                uuid(roomId),
                () -> post("/v1/photos/" + pending + "/complete", owner.accessToken(), null),
                () -> jdbc.sql("UPDATE gatherings SET status = 'closed', ended_at = now() - interval '25 hours'"
                                + " WHERE id = :id")
                        .param("id", uuid(gatheringId))
                        .update());
        assertError(free, 409, "GATHERING_CLOSED");
        assertThat(photoStatus(pending)).isEqualTo("pending");

        String event = createRoom(owner, "결혼식");
        prepay(event, "small", seoulDay(0));
        String late = uploadFilesOnly(owner, eventGathering(event));
        Response prepaid = whileLocked(
                LOCK_ROOM,
                uuid(event),
                () -> post("/v1/photos/" + late + "/complete", owner.accessToken(), null),
                () -> jdbc.sql("UPDATE rooms SET upload_from = now() - interval '2 days',"
                                + " upload_until = now() - interval '1 second' WHERE id = :id")
                        .param("id", uuid(event))
                        .update());
        assertError(prepaid, 409, "UPLOAD_PERIOD_OVER");
        assertThat(photoStatus(late)).isEqualTo("pending");
    }

    // ---- withdrawal racing an upload or a join

    @Test
    void nothingIsStartedForAParticipantBeingWithdrawn() throws Exception {
        Session owner = newUser("방장");
        Session leaver = newUser("탈퇴");
        String roomId = createRoom(owner, "우리 방");
        join(leaver, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String hash = newHash();

        Response started = whileLocked(
                LOCK_USER,
                uuid(leaver.userId()),
                () -> startUpload(leaver, gatheringId, hash, "camera"),
                () -> markDeleted(leaver));

        assertError(started, 401, "UNAUTHORIZED");
        assertThat(jdbc.sql("SELECT count(*) FROM photos WHERE content_hash = :hash")
                        .param("hash", hash)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void nothingIsCompletedForAParticipantBeingWithdrawn() throws Exception {
        Session owner = newUser("방장");
        Session leaver = newUser("탈퇴");
        String roomId = createRoom(owner, "우리 방");
        join(leaver, roomId, owner);
        String pending = uploadFilesOnly(leaver, startGathering(owner, roomId));

        Response completed = whileLocked(
                LOCK_USER,
                uuid(leaver.userId()),
                () -> post("/v1/photos/" + pending + "/complete", leaver.accessToken(), null),
                () -> markDeleted(leaver));

        assertError(completed, 401, "UNAUTHORIZED");
        assertThat(photoStatus(pending)).isEqualTo("pending");
    }

    @Test
    void aParticipantBeingWithdrawnDoesNotJoin() throws Exception {
        Session owner = newUser("방장");
        Session leaver = newUser("탈퇴");
        String roomId = createRoom(owner, "우리 방");
        String code = createInvite(owner, roomId);

        Response accepted = whileLocked(
                LOCK_USER,
                uuid(leaver.userId()),
                () -> post("/v1/invites/" + code + "/accept", leaver.accessToken(), null),
                () -> markDeleted(leaver));

        assertError(accepted, 401, "UNAUTHORIZED");
        assertThat(jdbc.sql("SELECT count(*) FROM room_members WHERE user_id = :id")
                        .param("id", uuid(leaver.userId()))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    // ---- free retention and locked photos

    @Test
    void freeRetentionWaitsForTheLockDateShownToPeople() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String locked = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(locked)).isTrue();
        endGathering(owner, gatheringId);
        endedAgo(gatheringId, "31 days");
        jdbc.sql("UPDATE photos SET lock_expires_at = now() + interval '1 day' WHERE id = :id")
                .param("id", uuid(locked))
                .update();

        dailyJobs.removePhotosPastFreeRetention(Instant.now());

        assertThat(photoStatus(locked)).isEqualTo("ready");
        JsonNode room = get("/v1/rooms/" + roomId, owner.accessToken()).body();
        assertThat(Instant.parse(room.get("photoDeletion").get("at").asText()))
                .isEqualTo(Instant.parse(room.get("lockedPhotos").get("expiresAt").asText()));

        // Once the date has passed the gathering goes as usual.
        jdbc.sql("UPDATE photos SET lock_expires_at = now() - interval '1 second' WHERE id = :id")
                .param("id", uuid(locked))
                .update();
        dailyJobs.removePhotosPastFreeRetention(Instant.now());
        assertThat(photoStatus(locked)).isEqualTo("removed");
    }

    private void markDeleted(Session user) {
        jdbc.sql("UPDATE users SET status = 'deleted', deleted_at = now() WHERE id = :id")
                .param("id", uuid(user.userId()))
                .update();
    }

    private void endedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '60 days', ended_at = now() - interval '"
                        + ago + "' WHERE id = :id")
                .param("id", uuid(gatheringId))
                .update();
    }

    private static String path(String gatheringId) {
        return "/v1/gatherings/" + gatheringId + "/photos";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static int put(String url, String contentType, byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }
}
