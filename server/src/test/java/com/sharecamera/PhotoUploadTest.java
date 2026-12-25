package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PhotoUploadTest extends IntegrationTest {

    @Test
    void uploadGoesFromPendingToReadyAndShowsInTheAlbum() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);

        Response started = startUpload(owner, gatheringId, newHash(), "camera");

        assertThat(started.status()).isEqualTo(200);
        JsonNode pending = started.body().get("photo");
        String photoId = pending.get("id").asText();
        assertThat(pending.get("status").asText()).isEqualTo("pending");
        assertThat(pending.get("gatheringId").asText()).isEqualTo(gatheringId);
        assertThat(pending.get("uploaderId").asText()).isEqualTo(owner.userId());
        assertThat(pending.get("source").asText()).isEqualTo("camera");
        assertThat(pending.get("width").asInt()).isEqualTo(4032);
        assertThat(pending.get("height").asInt()).isEqualTo(3024);
        assertThat(pending.get("takenAt").asText()).isEqualTo("2026-12-24T10:15:30Z");
        assertThat(pending.get("uploadedAt").isNull()).isTrue();
        assertThat(pending.get("locked").asBoolean()).isFalse();
        assertThat(pending.get("mine").asBoolean()).isTrue();
        assertThat(pending.get("thumbUrl").isNull()).isTrue();
        assertThat(pending.get("previewUrl").isNull()).isTrue();

        // A pending photo is not in the album and does not count.
        assertThat(listPhotos(friend, gatheringId)).isEmpty();
        assertThat(get("/v1/gatherings/" + gatheringId, friend.accessToken()).body().get("photoCount").asInt())
                .isZero();

        // The app uploads straight to the storage with the presigned addresses.
        putFiles(started.body().get("uploads"));
        Response completed = post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null);

        assertThat(completed.status()).isEqualTo(200);
        assertThat(completed.body().get("status").asText()).isEqualTo("ready");
        assertThat(completed.body().get("uploadedAt").asText()).isNotBlank();
        assertThat(completed.body().get("locked").asBoolean()).isFalse();
        assertThat(completed.body().get("lockExpiresAt").isNull()).isTrue();
        // The auto-close timer runs from the last photo.
        assertThat(jdbc.sql("SELECT last_photo_at IS NOT NULL FROM gatherings WHERE id = :id")
                        .param("id", UUID.fromString(gatheringId))
                        .query(Boolean.class)
                        .single())
                .isTrue();

        // The friend sees it and can fetch the reduced images and the original from the storage.
        List<JsonNode> album = listPhotos(friend, gatheringId);
        assertThat(album).hasSize(1);
        JsonNode seen = album.get(0);
        assertThat(seen.get("id").asText()).isEqualTo(photoId);
        assertThat(seen.get("mine").asBoolean()).isFalse();
        assertThat(seen.get("hearted").asBoolean()).isFalse();
        assertThat(httpGet(seen.get("thumbUrl").asText()).body()).isEqualTo("thumbUrl");
        assertThat(httpGet(seen.get("previewUrl").asText()).body()).isEqualTo("previewUrl");
        Response original = get("/v1/photos/" + photoId + "/original-url", friend.accessToken());
        assertThat(original.status()).isEqualTo(200);
        assertThat(original.body().get("expiresAt").asText()).isNotBlank();
        assertThat(httpGet(original.body().get("url").asText()).body()).isEqualTo("originalUrl");

        Response detail = get("/v1/gatherings/" + gatheringId, friend.accessToken());
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.body().get("id").asText()).isEqualTo(gatheringId);
        assertThat(detail.body().get("photoCount").asInt()).isEqualTo(1);
        assertThat(detail.body().get("visibleCount").asInt()).isEqualTo(1);
        assertThat(detail.body().get("lockedCount").asInt()).isZero();
        assertThat(get("/v1/rooms/" + roomId + "/gatherings", owner.accessToken())
                        .body()
                        .get("gatherings")
                        .get(0)
                        .get("photoCount")
                        .asInt())
                .isEqualTo(1);
    }

    @Test
    void theBucketIsNotPublic() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        JsonNode photo = uploadPhoto(owner, gatheringId);

        // The same object without the signature is refused.
        String signed = photo.get("thumbUrl").asText();
        String unsigned = signed.substring(0, signed.indexOf('?'));
        assertThat(httpGet(signed).statusCode()).isEqualTo(200);
        assertThat(httpGet(unsigned).statusCode()).isEqualTo(403);
    }

    @Test
    void completeFailsWhileFilesAreMissing() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        Response started = startUpload(owner, gatheringId, newHash(), "camera");
        String photoId = started.body().get("photo").get("id").asText();

        assertError(post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null), 409, "UPLOAD_INCOMPLETE");

        // Two of three files are still not enough.
        JsonNode uploads = started.body().get("uploads");
        assertThat(httpPut(uploads.get("originalUrl").asText(), new byte[] {1})).isEqualTo(200);
        assertThat(httpPut(uploads.get("thumbUrl").asText(), new byte[] {1})).isEqualTo(200);
        assertError(post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null), 409, "UPLOAD_INCOMPLETE");
        assertThat(photoStatus(photoId)).isEqualTo("pending");

        assertThat(httpPut(uploads.get("previewUrl").asText(), new byte[] {1})).isEqualTo(200);
        assertThat(post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null).status())
                .isEqualTo(200);
    }

    @Test
    void completeIsIdempotent() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        JsonNode photo = uploadPhoto(owner, gatheringId);
        String photoId = photo.get("id").asText();

        Response again = post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null);

        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().get("uploadedAt").asText()).isEqualTo(photo.get("uploadedAt").asText());
        assertThat(get("/v1/gatherings/" + gatheringId, owner.accessToken()).body().get("photoCount").asInt())
                .isEqualTo(1);
    }

    @Test
    void sameHashFromTheSameUploaderIsOnePhoto() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String hash = newHash();

        Response first = startUpload(owner, gatheringId, hash, "camera");
        String photoId = first.body().get("photo").get("id").asText();

        // Still pending: the same row comes back with fresh upload addresses.
        Response retry = startUpload(owner, gatheringId, hash, "camera");
        assertThat(retry.body().get("photo").get("id").asText()).isEqualTo(photoId);
        assertThat(retry.body().get("uploads").get("originalUrl").asText()).isNotBlank();

        putFiles(retry.body().get("uploads"));
        assertThat(post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null).status())
                .isEqualTo(200);

        // Ready: "가져오기" of a photo the camera already uploaded gets the photo back and nothing to upload.
        Response imported = startUpload(owner, gatheringId, hash, "import");
        assertThat(imported.status()).isEqualTo(200);
        assertThat(imported.body().get("photo").get("id").asText()).isEqualTo(photoId);
        assertThat(imported.body().get("photo").get("status").asText()).isEqualTo("ready");
        assertThat(imported.body().get("uploads").isNull()).isTrue();

        // Another person's identical file is their own photo.
        Response friends = startUpload(friend, gatheringId, hash, "camera");
        assertThat(friends.body().get("photo").get("id").asText()).isNotEqualTo(photoId);
        assertThat(friends.body().get("uploads").isNull()).isFalse();

        // After taking the photo out, the same file can be uploaded again as a new photo.
        assertThat(delete("/v1/photos/" + photoId, owner.accessToken(), null).status()).isEqualTo(204);
        Response reuploaded = startUpload(owner, gatheringId, hash, "camera");
        assertThat(reuploaded.status()).isEqualTo(200);
        assertThat(reuploaded.body().get("photo").get("id").asText()).isNotEqualTo(photoId);
        assertThat(reuploaded.body().get("photo").get("status").asText()).isEqualTo("pending");
    }

    @Test
    void cameraNeedsAnOpenGatheringAndImportHasAWindowAfterTheEnd() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startGathering(owner, roomId);
        String startedBeforeEnd = startUpload(owner, gatheringId, newHash(), "camera")
                .body()
                .get("photo")
                .get("id")
                .asText();
        endGathering(owner, gatheringId);

        assertError(startUpload(owner, gatheringId, newHash(), "camera"), 409, "GATHERING_CLOSED");

        // Configured import window is 24 hours after the end.
        Response imported = startUpload(owner, gatheringId, newHash(), "import");
        assertThat(imported.status()).isEqualTo(200);
        assertThat(imported.body().get("photo").get("source").asText()).isEqualTo("import");

        // An upload that was started while the gathering was open can still finish.
        Response resumed = startUpload(owner, gatheringId, hashOf(startedBeforeEnd), "camera");
        assertThat(resumed.status()).isEqualTo(200);
        putFiles(resumed.body().get("uploads"));
        assertThat(post("/v1/photos/" + startedBeforeEnd + "/complete", owner.accessToken(), null).status())
                .isEqualTo(200);

        setEndedAgo(gatheringId, "23 hours");
        assertThat(startUpload(owner, gatheringId, newHash(), "import").status()).isEqualTo(200);
        setEndedAgo(gatheringId, "25 hours");
        assertError(startUpload(owner, gatheringId, newHash(), "import"), 409, "GATHERING_CLOSED");
    }

    @Test
    void aCameraPhotoTakenDuringTheGatheringIsAcceptedAfterItEndedWhileTheImportWindowIsOpen() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startGathering(owner, roomId);
        // The gathering ran from 3 hours ago to 1 hour ago.
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '3 hours' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
        endGathering(owner, gatheringId);
        setEndedAgo(gatheringId, "1 hour");
        Instant now = Instant.now();

        // Waiting in the upload queue without a connection when the gathering ended.
        Response late = startCameraUpload(owner, gatheringId, now.minus(Duration.ofHours(2)));
        assertThat(late.status()).isEqualTo(200);
        assertThat(late.body().get("photo").get("source").asText()).isEqualTo("camera");
        putFiles(late.body().get("uploads"));
        Response completed =
                post("/v1/photos/" + late.body().get("photo").get("id").asText() + "/complete", owner.accessToken(), null);
        assertThat(completed.status()).isEqualTo(200);
        assertThat(completed.body().get("status").asText()).isEqualTo("ready");

        // Taken before the gathering started or after it ended: not a photo of this gathering.
        assertError(startCameraUpload(owner, gatheringId, now.minus(Duration.ofHours(4))), 409, "GATHERING_CLOSED");
        assertError(startCameraUpload(owner, gatheringId, now.minus(Duration.ofMinutes(30))), 409, "GATHERING_CLOSED");

        // Once the import window (24 hours) is over, late camera photos are refused as well.
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '30 hours' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
        setEndedAgo(gatheringId, "25 hours");
        assertError(startCameraUpload(owner, gatheringId, now.minus(Duration.ofHours(26))), 409, "GATHERING_CLOSED");
    }

    @Test
    void aLateCameraPhotoIsStillJudgedAgainstTheLimitByTheServer() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '1 hour' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
        endGathering(owner, gatheringId);

        Response late = startCameraUpload(owner, gatheringId, Instant.now().minus(Duration.ofMinutes(30)));
        assertThat(late.status()).isEqualTo(200);
        putFiles(late.body().get("uploads"));
        Response completed =
                post("/v1/photos/" + late.body().get("photo").get("id").asText() + "/complete", owner.accessToken(), null);

        assertThat(completed.body().get("locked").asBoolean()).isTrue();
    }

    @Test
    void uploadRequestIsValidated() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startGathering(owner, createRoom(owner, "우리 방"));
        String path = "/v1/gatherings/" + gatheringId + "/photos";

        for (Map.Entry<String, Object> bad : List.<Map.Entry<String, Object>>of(
                Map.entry("contentHash", "short"),
                Map.entry("byteSize", 0),
                Map.entry("width", 0),
                Map.entry("height", -1),
                Map.entry("mimeType", "video/mp4"),
                Map.entry("takenAt", "yesterday"),
                Map.entry("source", "screenshot"))) {
            Map<String, Object> request = new HashMap<>(uploadRequest(newHash(), "camera"));
            request.put(bad.getKey(), bad.getValue());
            assertError(post(path, owner.accessToken(), request), 400, "VALIDATION");
        }
        Map<String, Object> missing = new HashMap<>(uploadRequest(newHash(), "camera"));
        missing.remove("takenAt");
        assertError(post(path, owner.accessToken(), missing), 400, "VALIDATION");

        assertError(
                post("/v1/gatherings/" + UUID.randomUUID() + "/photos", owner.accessToken(), uploadRequest(newHash(), "camera")),
                404,
                "NOT_FOUND");
    }

    @Test
    void onlyMembersUploadAndOnlyTheUploaderCompletes() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        Session unconfirmed = login("kakao", uniqueProviderUserId());
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(unconfirmed, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadFilesOnly(owner, gatheringId);

        assertError(startUpload(outsider, gatheringId, newHash(), "camera"), 403, "FORBIDDEN");
        assertError(startUpload(unconfirmed, gatheringId, newHash(), "camera"), 403, "AGE_NOT_CONFIRMED");
        assertError(get("/v1/gatherings/" + gatheringId + "/photos", outsider.accessToken()), 403, "FORBIDDEN");
        assertError(get("/v1/gatherings/" + gatheringId, outsider.accessToken()), 403, "FORBIDDEN");
        assertError(post("/v1/photos/" + photoId + "/complete", friend.accessToken(), null), 403, "FORBIDDEN");
        assertThat(photoStatus(photoId)).isEqualTo("pending");
        assertError(
                post("/v1/photos/" + UUID.randomUUID() + "/complete", owner.accessToken(), null), 404, "NOT_FOUND");

        // After leaving the room its photos are out of reach.
        JsonNode photo = uploadPhoto(owner, gatheringId);
        assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status())
                .isEqualTo(204);
        assertError(get("/v1/gatherings/" + gatheringId + "/photos", friend.accessToken()), 403, "FORBIDDEN");
        assertError(
                get("/v1/photos/" + photo.get("id").asText() + "/original-url", friend.accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void noTableHasALocationColumn() {
        List<String> suspicious = jdbc.sql("""
                        SELECT table_name || '.' || column_name FROM information_schema.columns
                         WHERE table_schema = 'public'
                           AND (column_name ~* '(^|_)(lat|lng|lon|latitude|longitude|gps|geo|location|place|address)($|_)')
                        """)
                .query(String.class)
                .list();
        assertThat(suspicious).isEmpty();
    }

    private List<JsonNode> listPhotos(Session viewer, String gatheringId) throws Exception {
        Response response = get("/v1/gatherings/" + gatheringId + "/photos", viewer.accessToken());
        assertThat(response.status()).isEqualTo(200);
        List<JsonNode> photos = new java.util.ArrayList<>();
        response.body().get("photos").forEach(photos::add);
        return photos;
    }

    private Response startCameraUpload(Session uploader, String gatheringId, Instant takenAt) throws Exception {
        Map<String, Object> request = new HashMap<>(uploadRequest(newHash(), "camera"));
        request.put("takenAt", takenAt.toString());
        return post("/v1/gatherings/" + gatheringId + "/photos", uploader.accessToken(), request);
    }

    private String hashOf(String photoId) {
        return (String) photoRow(photoId).get("content_hash");
    }

    private void setEndedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }
}
