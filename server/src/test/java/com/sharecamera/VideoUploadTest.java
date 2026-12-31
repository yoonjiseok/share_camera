package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.photo.DailyPhotoJobs;
import com.sharecamera.storage.StorageDeletionJob;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;

/**
 * Video in prepaid rooms (CLAUDE.md "동영상"): at most 5 minutes and a size cap per video, 10
 * videos per uploader, a byte cap per room by tier; refused, never locked; outside the photo caps,
 * inside the album counts. The byte values are shrunk here so that nothing large is uploaded.
 */
class VideoUploadTest extends IntegrationTest {

    private static final int PART = 5 * 1024 * 1024;
    private static final long MAX_BYTES = 20_000_000;
    private static final long SMALL_ROOM = 30_000_000;
    private static final long MEDIUM_ROOM = 40_000_000;
    private static final long LARGE_ROOM = 50_000_000;
    /** Two full parts and a shorter last one. */
    private static final int VIDEO_BYTES = 11_000_000;

    @DynamicPropertySource
    static void videoProperties(DynamicPropertyRegistry registry) {
        registry.add("app.video.part-size", () -> PART);
        registry.add("app.video.max-bytes", () -> MAX_BYTES);
        registry.add("app.video.small-room-bytes", () -> SMALL_ROOM);
        registry.add("app.video.medium-room-bytes", () -> MEDIUM_ROOM);
        registry.add("app.video.large-room-bytes", () -> LARGE_ROOM);
        registry.add("app.video.max-part-addresses", () -> 5);
        registry.add("app.rate-limit.upload-parts.max", () -> 40);
        registry.add("app.prepaid.max-photos", () -> 4);
        registry.add("app.prepaid.max-photos-per-uploader", () -> 3);
    }

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Autowired
    StorageDeletionJob deletionJob;

    @Autowired
    TransactionTemplate tx;

    private record Room(Session owner, String roomId, String gatheringId) {}

    private Room prepaidRoom(String tier) throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, tier, seoulDay(0));
        return new Room(owner, roomId, eventGathering(roomId));
    }

    // ---- who may

    @Test
    void freeAndSubscribedRoomsTakeNoVideo() throws Exception {
        Session owner = newUser("방장");
        String free = createRoom(owner, "무료");
        String gathering = startGathering(owner, free);
        Response refused = startVideo(owner, gathering, newHash(), 1000);
        assertError(refused, 409, "VIDEO_NOT_ALLOWED");
        assertThat(refused.body().get("message").asText()).contains("선결제");

        subscribe(free);
        assertError(startVideo(owner, gathering, newHash(), 1000), 409, "VIDEO_NOT_ALLOWED");
        assertThat(room(owner, free).get("video").get("allowed").asBoolean()).isFalse();
    }

    @Test
    void outsidersAndKickedParticipantsAreRefused() throws Exception {
        Room room = prepaidRoom("small");
        Session stranger = newUser("남");
        assertError(startVideo(stranger, room.gatheringId(), newHash(), 1000), 403, "FORBIDDEN");

        Session guest = newGuest("하객", room.roomId(), room.owner());
        String photoId = started(startVideo(guest, room.gatheringId(), newHash(), 1000));
        assertError(partUrls(stranger, photoId, 1), 403, "FORBIDDEN");
        assertError(partUrls(room.owner(), photoId, 1), 403, "FORBIDDEN");
        assertError(get("/v1/photos/" + photoId + "/parts", room.owner().accessToken()), 403, "FORBIDDEN");

        assertThat(post("/v1/rooms/" + room.roomId() + "/members/" + guest.userId() + "/kick",
                        room.owner().accessToken(), Map.of("removePhotos", false))
                        .status())
                .isEqualTo(200);
        assertError(partUrls(guest, photoId, 1), 403, "FORBIDDEN");
        assertError(get("/v1/photos/" + photoId + "/parts", guest.accessToken()), 403, "FORBIDDEN");
        assertError(complete(guest, photoId), 403, "FORBIDDEN");
    }

    @Test
    void outsideTheUploadPeriodNothingStarts() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(10));
        assertError(startVideo(owner, eventGathering(roomId), newHash(), 1000), 409, "UPLOAD_NOT_OPEN_YET");
    }

    // ---- caps

    @Test
    void durationSizeAndTypeAreCapped() throws Exception {
        Room room = prepaidRoom("large");

        Map<String, Object> request = videoRequest(newHash(), 1000);
        request.put("durationMs", 300_001);
        assertError(startVideo(room, request), 400, "VIDEO_TOO_LONG");
        request.put("durationMs", 300_000);
        assertThat(startVideo(room, request).status()).isEqualTo(200);

        assertError(startVideo(room.owner(), room.gatheringId(), newHash(), MAX_BYTES + 1), 400, "VIDEO_TOO_LARGE");
        assertThat(startVideo(room.owner(), room.gatheringId(), newHash(), MAX_BYTES).status())
                .isEqualTo(200);

        request = videoRequest(newHash(), 1000);
        request.put("mimeType", "video/webm");
        assertError(startVideo(room, request), 400, "VIDEO_TYPE_NOT_SUPPORTED");
        request.put("mimeType", "video/quicktime");
        assertThat(startVideo(room, request).status()).isEqualTo(200);

        request = videoRequest(newHash(), 1000);
        request.remove("durationMs");
        assertError(startVideo(room, request), 400, "VALIDATION");
        request = videoRequest(newHash(), 0);
        assertError(startVideo(room, request), 400, "VALIDATION");
    }

    @Test
    void theEleventhVideoOfOneUploaderIsRefused() throws Exception {
        Room room = prepaidRoom("small");
        seedVideos(room.gatheringId(), room.owner(), 9, 1000);
        String tenth = started(startVideo(room.owner(), room.gatheringId(), newHash(), 1000));

        assertError(startVideo(room.owner(), room.gatheringId(), newHash(), 1000), 409, "VIDEO_UPLOADER_CAP");
        // The tenth itself can be resumed, and someone else still has room.
        assertThat(startVideo(room.owner(), room.gatheringId(), (String) photoRow(tenth).get("content_hash"), 1000)
                        .status())
                .isEqualTo(200);
        Session guest = newGuest("하객", room.roomId(), room.owner());
        assertThat(startVideo(guest, room.gatheringId(), newHash(), 1000).status())
                .isEqualTo(200);
    }

    @Test
    void theRoomsVideoBytesAreCappedByTier() throws Exception {
        for (var tier : Map.of("small", SMALL_ROOM, "medium", MEDIUM_ROOM, "large", LARGE_ROOM)
                .entrySet()) {
            Room room = prepaidRoom(tier.getKey());
            seedVideos(room.gatheringId(), room.owner(), 1, tier.getValue() - 5000);
            assertError(startVideo(room.owner(), room.gatheringId(), newHash(), 5001), 409, "VIDEO_ROOM_CAP");
            assertThat(startVideo(room.owner(), room.gatheringId(), newHash(), 5000).status())
                    .isEqualTo(200);
            // What is under way is reserved.
            Response full = startVideo(room.owner(), room.gatheringId(), newHash(), 1);
            assertError(full, 409, "VIDEO_ROOM_CAP");
            JsonNode video = room(room.owner(), room.roomId()).get("video");
            assertThat(video.get("roomBytesLimit").asLong()).isEqualTo(tier.getValue());
            assertThat(video.get("roomBytesUsed").asLong()).isEqualTo(tier.getValue());
        }
    }

    @Test
    void completionDecidesTheCapsAgainAndTakesTheVideoOut() throws Exception {
        Room room = prepaidRoom("small");
        String photoId = uploadVideoParts(room.owner(), room.gatheringId(), 1000);
        seedVideos(room.gatheringId(), room.owner(), 10, 1000);

        assertError(complete(room.owner(), photoId), 409, "VIDEO_UPLOADER_CAP");
        assertThat(photoStatus(photoId)).isEqualTo("removed");

        Room other = prepaidRoom("small");
        String late = uploadVideoParts(other.owner(), other.gatheringId(), 1000);
        seedVideos(other.gatheringId(), other.owner(), 1, SMALL_ROOM - 999);
        assertError(complete(other.owner(), late), 409, "VIDEO_ROOM_CAP");
        assertThat(photoStatus(late)).isEqualTo("removed");
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        assertThat(objectExists((String) photoRow(late).get("original_key"))).isFalse();
    }

    @Test
    void videosAndPhotoCapsDoNotTouchEachOtherButCountsIncludeBoth() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        // Videos up to the uploader cap leave the photo cap (3 per uploader, 4 per room) alone.
        seedVideos(room.gatheringId(), owner, 10, 1000);
        for (int i = 0; i < 3; i++) {
            uploadPhoto(owner, room.gatheringId());
        }
        assertError(startUpload(owner, room.gatheringId(), newHash(), "picker"), 409, "UPLOADER_PHOTO_CAP");

        // And photos at their cap leave videos alone.
        Session guest = newGuest("하객", room.roomId(), owner);
        uploadPhoto(guest, room.gatheringId());
        assertError(startUpload(guest, room.gatheringId(), newHash(), "picker"), 409, "ROOM_PHOTO_CAP");
        JsonNode video = uploadVideo(guest, room.gatheringId(), 1000);
        assertThat(video.get("locked").asBoolean()).isFalse();

        JsonNode detail = get("/v1/gatherings/" + room.gatheringId(), owner.accessToken()).body();
        assertThat(detail.get("photoCount").asInt()).isEqualTo(15);
        assertThat(detail.get("uploaderCounts").get(0).get("count").asInt()).isEqualTo(13);
        assertThat(detail.get("uploaderCounts").get(1).get("count").asInt()).isEqualTo(2);
        JsonNode prepaid = room(owner, room.roomId()).get("prepaid");
        assertThat(prepaid.get("photoCount").asInt()).isEqualTo(4);
        assertThat(prepaid.get("myPhotoCount").asInt()).isEqualTo(3);
        JsonNode state = room(guest, room.roomId()).get("video");
        assertThat(state.get("allowed").asBoolean()).isTrue();
        assertThat(state.get("maxDurationSeconds").asInt()).isEqualTo(300);
        assertThat(state.get("maxBytes").asLong()).isEqualTo(MAX_BYTES);
        assertThat(state.get("perUploader").asInt()).isEqualTo(10);
        assertThat(state.get("uploaderCount").asInt()).isEqualTo(1);
        assertThat(state.get("roomBytesUsed").asLong()).isEqualTo(11_000);
        assertThat(state.get("partSize").asLong()).isEqualTo(PART);
    }

    // ---- the upload itself

    @Test
    void aVideoIsUploadedInPartsAndPlayedAndDownloaded() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        byte[] content = bytes(VIDEO_BYTES);
        String hash = newHash();

        Response started = startVideo(owner, room.gatheringId(), hash, content.length);
        String photoId = started(started);
        JsonNode photo = started.body().get("photo");
        assertThat(photo.get("mediaType").asText()).isEqualTo("video");
        assertThat(photo.get("durationMs").asInt()).isEqualTo(12_000);
        JsonNode upload = started.body().get("upload");
        assertThat(upload.get("partSize").asLong()).isEqualTo(PART);
        assertThat(upload.get("partCount").asInt()).isEqualTo(3);
        assertThat(upload.get("assembled").asBoolean()).isFalse();
        putPosters(upload);

        JsonNode urls = partUrls(owner, photoId, 1, 2, 3).body().get("parts");
        assertThat(urls.get(2).get("byteSize").asLong()).isEqualTo(VIDEO_BYTES - 2L * PART);
        for (int part = 1; part <= 3; part++) {
            assertThat(putPart(urls.get(part - 1), slice(content, part))).isEqualTo(200);
        }
        JsonNode listed = get("/v1/photos/" + photoId + "/parts", owner.accessToken()).body();
        assertThat(listed.get("parts")).hasSize(3);
        assertThat(listed.get("parts").get(2).get("byteSize").asLong()).isEqualTo(VIDEO_BYTES - 2L * PART);

        Response completed = complete(owner, photoId);
        assertThat(completed.status()).isEqualTo(200);
        assertThat(completed.body().get("status").asText()).isEqualTo("ready");
        assertThat(completed.body().get("thumbUrl").asText()).isNotBlank();
        assertThat(photoRow(photoId).get("upload_id")).isNull();
        assertThat((String) photoRow(photoId).get("original_key")).startsWith("photos/");
        // Idempotent.
        assertThat(complete(owner, photoId).status()).isEqualTo(200);
        assertThat(startVideo(owner, room.gatheringId(), hash, content.length).body().get("upload").isNull())
                .isTrue();
        assertError(partUrls(owner, photoId, 1), 400, "VALIDATION");

        Instant before = Instant.now();
        JsonNode playback = get("/v1/photos/" + photoId + "/playback-url", owner.accessToken()).body();
        assertThat(Instant.parse(playback.get("expiresAt").asText()))
                .isBetween(before.plus(Duration.ofMinutes(59)), Instant.now().plus(Duration.ofMinutes(61)));
        HttpResponse<byte[]> range = getBytes(playback.get("url").asText(), "bytes=100-199");
        assertThat(range.statusCode()).isEqualTo(206);
        assertThat(range.body()).isEqualTo(Arrays.copyOfRange(content, 100, 200));
        assertThat(range.headers().firstValue("Content-Type")).hasValue("video/mp4");

        JsonNode original = get("/v1/photos/" + photoId + "/original-url", owner.accessToken()).body();
        assertThat(getBytes(original.get("url").asText(), null).body()).isEqualTo(content);

        JsonNode list = get("/v1/gatherings/" + room.gatheringId() + "/photos", owner.accessToken())
                .body()
                .get("photos");
        assertThat(list.get(0).get("mediaType").asText()).isEqualTo("video");
        assertThat(list.get(0).get("durationMs").asInt()).isEqualTo(12_000);

        assertError(get("/v1/photos/" + photoId + "/playback-url", newUser("남").accessToken()), 403, "FORBIDDEN");
        String picture = uploadPhoto(owner, room.gatheringId()).get("id").asText();
        assertError(get("/v1/photos/" + picture + "/playback-url", owner.accessToken()), 400, "VALIDATION");
    }

    @Test
    void anUploadIsResumedWithAddressesForTheMissingPartsOnly() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        byte[] content = bytes(VIDEO_BYTES);
        String hash = newHash();
        Response first = startVideo(owner, room.gatheringId(), hash, content.length);
        String photoId = started(first);
        putPosters(first.body().get("upload"));
        assertThat(putPart(partUrls(owner, photoId, 2).body().get("parts").get(0), slice(content, 2)))
                .isEqualTo(200);

        // A missing part is refused, and nothing is lost by it.
        assertError(complete(owner, photoId), 409, "UPLOAD_INCOMPLETE");
        assertThat(photoStatus(photoId)).isEqualTo("pending");

        // The page was closed: start again, ask what is there, send the rest.
        Response again = startVideo(owner, room.gatheringId(), hash, content.length);
        assertThat(started(again)).isEqualTo(photoId);
        JsonNode listed = get("/v1/photos/" + photoId + "/parts", owner.accessToken()).body();
        assertThat(listed.get("partCount").asInt()).isEqualTo(3);
        assertThat(listed.get("parts")).hasSize(1);
        assertThat(listed.get("parts").get(0).get("partNumber").asInt()).isEqualTo(2);
        JsonNode urls = partUrls(owner, photoId, 1, 3).body().get("parts");
        assertThat(putPart(urls.get(0), slice(content, 1))).isEqualTo(200);
        assertThat(putPart(urls.get(1), slice(content, 3))).isEqualTo(200);

        assertThat(complete(owner, photoId).status()).isEqualTo(200);
        JsonNode original = get("/v1/photos/" + photoId + "/original-url", owner.accessToken()).body();
        assertThat(getBytes(original.get("url").asText(), null).body()).isEqualTo(content);
    }

    @Test
    void completionCanBeRepeatedAfterThePartsWereAlreadyJoined() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        String photoId = uploadVideoParts(owner, room.gatheringId(), 1000);
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");
        // As after a completion that joined the parts and then stopped.
        var parts = S3.listParts(b -> b.bucket(BUCKET).key(key).uploadId(uploadId)).parts();
        S3.completeMultipartUpload(b -> b.bucket(BUCKET)
                .key(key)
                .uploadId(uploadId)
                .multipartUpload(m -> m.parts(parts.stream()
                        .map(p -> software.amazon.awssdk.services.s3.model.CompletedPart.builder()
                                .partNumber(p.partNumber())
                                .eTag(p.eTag())
                                .build())
                        .toList())));

        assertThat(get("/v1/photos/" + photoId + "/parts", owner.accessToken())
                        .body()
                        .get("assembled")
                        .asBoolean())
                .isTrue();
        assertThat(complete(owner, photoId).status()).isEqualTo(200);
    }

    @Test
    void aLostMultipartUploadIsStartedAnewByStart() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        String hash = newHash();
        String photoId = started(startVideo(owner, room.gatheringId(), hash, 1000));
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");
        S3.abortMultipartUpload(b -> b.bucket(BUCKET).key(key).uploadId(uploadId));

        assertError(get("/v1/photos/" + photoId + "/parts", owner.accessToken()), 409, "UPLOAD_RESTART_REQUIRED");
        assertThat(started(startVideo(owner, room.gatheringId(), hash, 1000))).isEqualTo(photoId);
        assertThat(photoRow(photoId).get("upload_id")).isNotEqualTo(uploadId);
        assertThat(get("/v1/photos/" + photoId + "/parts", owner.accessToken()).status())
                .isEqualTo(200);
    }

    @Test
    void aResumeMustDeclareTheSameFile() throws Exception {
        Room room = prepaidRoom("small");
        String hash = newHash();
        started(startVideo(room.owner(), room.gatheringId(), hash, 1000));
        assertError(startVideo(room.owner(), room.gatheringId(), hash, 1001), 400, "VALIDATION");
    }

    @Test
    void anAddressTakesOnlyThePartsDeclaredLength() throws Exception {
        Room room = prepaidRoom("small");
        String photoId = started(startVideo(room.owner(), room.gatheringId(), newHash(), 1000));
        JsonNode url = partUrls(room.owner(), photoId, 1).body().get("parts").get(0);
        assertThat(putPart(url, bytes(1001))).isEqualTo(403);
        assertThat(putPart(url, bytes(999))).isEqualTo(403);
        assertThat(putPart(url, bytes(1000))).isEqualTo(200);
    }

    @Test
    void aSizeThatDiffersTakesTheVideoOutAndItsData() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        Response started = startVideo(owner, room.gatheringId(), newHash(), 1000);
        String photoId = started(started);
        putPosters(started.body().get("upload"));
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");
        // Past the signed addresses: straight into the storage, with another length.
        S3.uploadPart(
                b -> b.bucket(BUCKET).key(key).uploadId(uploadId).partNumber(1),
                software.amazon.awssdk.core.sync.RequestBody.fromBytes(bytes(2000)));

        assertError(complete(owner, photoId), 400, "VALIDATION");
        assertThat(photoStatus(photoId)).isEqualTo("removed");
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        assertAborted(key, uploadId);
        assertThat(objectExists(key)).isFalse();
        assertThat(objectExists((String) photoRow(photoId).get("thumb_key"))).isFalse();
    }

    @Test
    void theRequestForPartAddressesIsBoundedAndRateLimited() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        String photoId = started(startVideo(owner, room.gatheringId(), newHash(), VIDEO_BYTES));
        assertError(partUrls(owner, photoId), 400, "VALIDATION");
        assertError(partUrls(owner, photoId, 0), 400, "VALIDATION");
        assertError(partUrls(owner, photoId, 4), 400, "VALIDATION");
        assertError(partUrls(owner, photoId, 1, 1), 400, "VALIDATION");
        assertError(partUrls(owner, photoId, 1, 2, 3, 1, 2, 3), 400, "VALIDATION");

        rateLimiter.reset();
        for (int i = 0; i < 40; i++) {
            assertThat(partUrls(owner, photoId, 1).status()).isEqualTo(200);
        }
        assertError(partUrls(owner, photoId, 1), 429, "RATE_LIMITED");
        assertError(get("/v1/photos/" + photoId + "/parts", owner.accessToken()), 429, "RATE_LIMITED");
    }

    @Test
    void thePhotoStartDoesNotHandOutAnAddressForAVideo() throws Exception {
        Room room = prepaidRoom("small");
        String hash = newHash();
        started(startVideo(room.owner(), room.gatheringId(), hash, 1000));
        assertError(startUpload(room.owner(), room.gatheringId(), hash, "picker"), 400, "VALIDATION");

        String photoHash = newHash();
        assertThat(startUpload(room.owner(), room.gatheringId(), photoHash, "picker").status())
                .isEqualTo(200);
        assertError(startVideo(room.owner(), room.gatheringId(), photoHash, 1000), 400, "VALIDATION");
    }

    // ---- giving up and taking out

    @Test
    void thePendingPurgeAbortsTheMultipartUpload() throws Exception {
        Room room = prepaidRoom("small");
        String photoId = uploadVideoParts(room.owner(), room.gatheringId(), 1000);
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");
        jdbc.sql("UPDATE photos SET created_at = now() - interval '8 days' WHERE id = :id")
                .param("id", UUID.fromString(photoId))
                .update();

        dailyJobs.run();
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        assertAborted(key, uploadId);
    }

    @Test
    void takingOutAPendingVideoAbortsItsUpload() throws Exception {
        Room room = prepaidRoom("small");
        String photoId = uploadVideoParts(room.owner(), room.gatheringId(), 1000);
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");

        assertThat(delete("/v1/photos/" + photoId, room.owner().accessToken(), null).status())
                .isEqualTo(204);
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        assertAborted(key, uploadId);
        assertError(complete(room.owner(), photoId), 410, "PHOTO_REMOVED");
        assertError(partUrls(room.owner(), photoId, 1), 410, "PHOTO_REMOVED");
    }

    @Test
    void takingOutAVideoDeletesItsThreeObjects() throws Exception {
        Room room = prepaidRoom("small");
        String photoId = uploadVideo(room.owner(), room.gatheringId(), 1000).get("id").asText();
        Map<String, Object> row = photoRow(photoId);
        List<String> keys = new ArrayList<>();
        for (String column : List.of("original_key", "thumb_key", "preview_key")) {
            keys.add((String) row.get(column));
        }
        keys.forEach(key -> assertThat(objectExists(key)).isTrue());

        assertThat(delete("/v1/photos/" + photoId, room.owner().accessToken(), null).status())
                .isEqualTo(204);
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        keys.forEach(key -> assertThat(objectExists(key)).isFalse());
    }

    @Test
    void aVideoCountsAsUseSoThePaymentIsNotRefunded() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID paymentId = prepay(roomId, "small", seoulDay(0));
        uploadVideo(owner, eventGathering(roomId), 1000);

        assertThatThrownBy(() -> paymentService.refund(paymentId, Instant.now()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("사진이 올라온");
    }

    @Test
    void aVideoUnderWayIsRefusedOnceTheRoomIsFreeAgain() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID paymentId = prepay(roomId, "small", seoulDay(0));
        String gathering = eventGathering(roomId);
        String photoId = uploadVideoParts(owner, gathering, 1000);
        paymentService.refund(paymentId, Instant.now());

        assertError(complete(owner, photoId), 409, "VIDEO_NOT_ALLOWED");
        assertThat(photoStatus(photoId)).isEqualTo("removed");
    }

    // ---- uploads that are never finished

    @Test
    void leavingReleasesTheBytesOfUnfinishedVideosAndAbortsThem() throws Exception {
        Room room = prepaidRoom("small");
        seedVideos(room.gatheringId(), room.owner(), 1, SMALL_ROOM - 1000);
        Session guest = newGuest("하객", room.roomId(), room.owner());
        String photoId = uploadVideoParts(guest, room.gatheringId(), 1000);
        String key = (String) photoRow(photoId).get("original_key");
        String uploadId = (String) photoRow(photoId).get("upload_id");
        assertError(startVideo(room.owner(), room.gatheringId(), newHash(), 1000), 409, "VIDEO_ROOM_CAP");

        assertThat(post("/v1/rooms/" + room.roomId() + "/leave", guest.accessToken(), null).status())
                .isEqualTo(204);

        assertThat(photoStatus(photoId)).isEqualTo("removed");
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));
        assertAborted(key, uploadId);
        assertThat(startVideo(room.owner(), room.gatheringId(), newHash(), 1000).status())
                .isEqualTo(200);
    }

    @Test
    void aStaleUnfinishedVideoHoldsNoBytesAndIsJudgedWhenItCompletes() throws Exception {
        Room room = prepaidRoom("small");
        seedVideos(room.gatheringId(), room.owner(), 1, SMALL_ROOM - 1500);
        Session guest = newGuest("하객", room.roomId(), room.owner());
        String stale = uploadVideoParts(guest, room.gatheringId(), 1000);
        assertError(startVideo(room.owner(), room.gatheringId(), newHash(), 1000), 409, "VIDEO_ROOM_CAP");

        jdbc.sql("UPDATE photos SET created_at = now() - interval '3 hours' WHERE id = :id")
                .param("id", UUID.fromString(stale))
                .update();
        assertThat(room(room.owner(), room.roomId()).get("video").get("roomBytesUsed").asLong())
                .isEqualTo(SMALL_ROOM - 1500);
        uploadVideo(room.owner(), room.gatheringId(), 1000);

        assertError(complete(guest, stale), 409, "VIDEO_ROOM_CAP");
        assertThat(photoStatus(stale)).isEqualTo("removed");
        assertThat(jdbc.sql("""
                        SELECT sum(byte_size) FROM photos
                         WHERE room_id = :id AND media_type = 'video' AND status = 'ready'
                        """)
                        .param("id", UUID.fromString(room.roomId()))
                        .query(Long.class)
                        .single())
                .isLessThanOrEqualTo(SMALL_ROOM);
    }

    @Test
    void theReplacementThatLosesARaceNeverDeletesTheWinnersFile() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        String hash = newHash();
        Response first = startVideo(owner, room.gatheringId(), hash, 1000);
        String photoId = started(first);
        putPosters(first.body().get("upload"));
        String key = (String) photoRow(photoId).get("original_key");
        String lost = (String) photoRow(photoId).get("upload_id");
        S3.abortMultipartUpload(b -> b.bucket(BUCKET).key(key).uploadId(lost));

        // Both find the upload lost and make a replacement before either can take the room lock.
        List<CompletableFuture<Response>> starts = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                    .param("id", UUID.fromString(room.roomId()))
                    .query()
                    .listOfRows();
            for (int i = 0; i < 2; i++) {
                starts.add(inThread(() -> startVideo(owner, room.gatheringId(), hash, 1000)));
            }
            for (int i = 0; i < 500 && waiting() < 2; i++) {
                HardeningSupport.sleep(10);
            }
            assertThat(waiting()).isEqualTo(2);
        });
        for (CompletableFuture<Response> start : starts) {
            assertThat(start.get(30, TimeUnit.SECONDS).status()).isEqualTo(200);
        }
        assertThat(S3.listMultipartUploads(b -> b.bucket(BUCKET).prefix(key)).uploads())
                .hasSize(2);

        JsonNode url = partUrls(owner, photoId, 1).body().get("parts").get(0);
        assertThat(putPart(url, bytes(1000))).isEqualTo(200);
        String winner = (String) photoRow(photoId).get("upload_id");
        // The winner's file is joined, and the hourly job runs before the photo is complete.
        var parts = S3.listParts(b -> b.bucket(BUCKET).key(key).uploadId(winner)).parts();
        S3.completeMultipartUpload(b -> b.bucket(BUCKET)
                .key(key)
                .uploadId(winner)
                .multipartUpload(m -> m.parts(parts.stream()
                        .map(p -> software.amazon.awssdk.services.s3.model.CompletedPart.builder()
                                .partNumber(p.partNumber())
                                .eTag(p.eTag())
                                .build())
                        .toList())));
        deletionJob.deleteDue(Instant.now().plus(Duration.ofHours(2)));

        assertThat(objectExists(key)).isTrue();
        assertThat(S3.listMultipartUploads(b -> b.bucket(BUCKET).prefix(key)).uploads())
                .isEmpty();
        assertThat(complete(owner, photoId).status()).isEqualTo(200);
    }

    @Test
    void aSecondCompletionOfAVideoDoesNotCopyItWhileTheFirstRuns() throws Exception {
        Room room = prepaidRoom("small");
        Session owner = room.owner();
        String photoId = uploadVideoParts(owner, room.gatheringId(), 1000);

        List<CompletableFuture<Response>> completions = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR UPDATE")
                    .param("id", UUID.fromString(room.roomId()))
                    .query()
                    .listOfRows();
            completions.add(inThread(() -> complete(owner, photoId)));
            for (int i = 0; i < 500 && waiting() < 1; i++) {
                HardeningSupport.sleep(10);
            }
            assertThat(waiting()).isEqualTo(1);
            // Answered while the first one still waits for the room.
            try {
                assertError(
                        inThread(() -> complete(owner, photoId)).get(10, TimeUnit.SECONDS), 429, "RATE_LIMITED");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        assertThat(completions.get(0).get(30, TimeUnit.SECONDS).status()).isEqualTo(200);
        assertThat(complete(owner, photoId).status()).isEqualTo(200);
    }

    private int waiting() {
        return jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted")
                .query(Integer.class)
                .single();
    }

    private static <T> CompletableFuture<T> inThread(Callable<T> call) {
        CompletableFuture<T> result = new CompletableFuture<>();
        new Thread(() -> {
                    try {
                        result.complete(call.call());
                    } catch (Throwable e) {
                        result.completeExceptionally(e);
                    }
                })
                .start();
        return result;
    }

    // ---- helpers

    private JsonNode room(Session member, String roomId) throws Exception {
        return get("/v1/rooms/" + roomId, member.accessToken()).body();
    }

    private static Map<String, Object> videoRequest(String hash, long byteSize) {
        Map<String, Object> request = new HashMap<>();
        request.put("contentHash", hash);
        request.put("byteSize", byteSize);
        request.put("mimeType", "video/mp4");
        request.put("durationMs", 12_000);
        request.put("width", 1920);
        request.put("height", 1080);
        request.put("takenAt", "2026-12-24T10:15:30Z");
        request.put("source", "picker");
        request.put("thumbByteSize", "thumbUrl".length());
        request.put("previewByteSize", "previewUrl".length());
        return request;
    }

    private Response startVideo(Session uploader, String gatheringId, String hash, long byteSize) throws Exception {
        return post(
                "/v1/gatherings/" + gatheringId + "/videos", uploader.accessToken(), videoRequest(hash, byteSize));
    }

    private Response startVideo(Room room, Map<String, Object> request) throws Exception {
        return post("/v1/gatherings/" + room.gatheringId() + "/videos", room.owner().accessToken(), request);
    }

    private static String started(Response response) {
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("photo").get("id").asText();
    }

    private Response partUrls(Session uploader, String photoId, Integer... numbers) throws Exception {
        return post("/v1/photos/" + photoId + "/parts", uploader.accessToken(), Map.of("partNumbers", numbers));
    }

    private Response complete(Session uploader, String photoId) throws Exception {
        return post("/v1/photos/" + photoId + "/complete", uploader.accessToken(), null);
    }

    private static void putPosters(JsonNode upload) throws Exception {
        for (String field : List.of("thumbUrl", "previewUrl")) {
            assertThat(httpPut(upload.get(field).asText(), field.getBytes(StandardCharsets.UTF_8)))
                    .isEqualTo(200);
        }
    }

    private static int putPart(JsonNode part, byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(part.get("url").asText()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    private static HttpResponse<byte[]> getBytes(String url, String range) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).GET();
        if (range != null) {
            request.header("Range", range);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static byte[] bytes(int length) {
        byte[] content = new byte[length];
        new Random(length).nextBytes(content);
        return content;
    }

    private static byte[] slice(byte[] content, int partNumber) {
        int from = (partNumber - 1) * PART;
        return Arrays.copyOfRange(content, from, Math.min(content.length, from + PART));
    }

    /** Start, posters and every part; not completed. Only for one-part videos and small ones. */
    private String uploadVideoParts(Session uploader, String gatheringId, int size) throws Exception {
        Response response = startVideo(uploader, gatheringId, newHash(), size);
        String photoId = started(response);
        putPosters(response.body().get("upload"));
        JsonNode url = partUrls(uploader, photoId, 1).body().get("parts").get(0);
        assertThat(putPart(url, bytes(size))).isEqualTo(200);
        return photoId;
    }

    private JsonNode uploadVideo(Session uploader, String gatheringId, int size) throws Exception {
        Response completed = complete(uploader, uploadVideoParts(uploader, gatheringId, size));
        assertThat(completed.status()).isEqualTo(200);
        return completed.body();
    }

    private static void assertAborted(String key, String uploadId) {
        assertThatThrownBy(() -> S3.listParts(b -> b.bucket(BUCKET).key(key).uploadId(uploadId)))
                .isInstanceOf(NoSuchUploadException.class);
    }

    /** Ready videos straight into the table (no files), to reach a cap. */
    private void seedVideos(String gatheringId, Session uploader, int count, long byteSize) {
        seedReadyPhotos(gatheringId, uploader, count);
        jdbc.sql("""
                        UPDATE photos SET media_type = 'video', duration_ms = 1000, byte_size = :byteSize,
                               mime_type = 'video/mp4'
                         WHERE id IN (SELECT id FROM photos
                                       WHERE gathering_id = :gatheringId AND uploader_id = :uploaderId
                                         AND content_hash LIKE 'seed-%' AND media_type = 'photo')
                        """)
                .param("byteSize", byteSize)
                .param("gatheringId", UUID.fromString(gatheringId))
                .param("uploaderId", UUID.fromString(uploader.userId()))
                .update();
    }
}
