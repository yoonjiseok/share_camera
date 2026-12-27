package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.gathering.GatheringService;
import com.sharecamera.photo.DailyPhotoJobs;
import com.sharecamera.photo.PhotoRemover;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Prepaid rooms (CLAUDE.md "선결제", "선결제 방 업로드"): one event, uploads from the day before it
 * until the end of the 15th day after it (Korean dates), photos kept 90 days more. Safety
 * caps: 10,000 photos per room, 300 per participant.
 */
class PrepaidRoomTest extends HardeningSupport {

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Autowired
    PhotoRemover remover;

    @Autowired
    GatheringService gatheringService;

    @Test
    void activationSetsTheDatesClosesTheOpenGatheringAndOpensTheEventOne() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String earlier = startLimitedGathering(owner, roomId);
        seedReadyPhotos(earlier, owner, 100);
        String locked = uploadPhoto(owner, earlier).get("id").asText();
        assertThat(photoLocked(locked)).isTrue();
        LocalDate eventDate = seoulDay(20);

        prepay(roomId, "medium", eventDate);

        JsonNode room = room(owner, roomId);
        assertThat(room.get("plan").asText()).isEqualTo("prepaid");
        assertThat(room.get("maxMembers").asInt()).isEqualTo(150);
        JsonNode prepaid = room.get("prepaid");
        assertThat(prepaid.get("tier").asText()).isEqualTo("medium");
        assertThat(prepaid.get("eventDate").asText()).isEqualTo(eventDate.toString());
        assertDates(prepaid, eventDate);
        assertThat(prepaid.get("canChangeEventDate").asBoolean()).isTrue();
        assertThat(prepaid.get("photoCount").asInt()).isEqualTo(101);
        assertThat(prepaid.get("myPhotoCount").asInt()).isEqualTo(101);
        assertThat(prepaid.get("maxPhotos").asInt()).isEqualTo(10000);
        assertThat(prepaid.get("maxPhotosPerUploader").asInt()).isEqualTo(300);
        assertThat(room.get("openGathering").get("id").asText())
                .isEqualTo(prepaid.get("eventGatheringId").asText());
        assertThat(get("/v1/gatherings/" + earlier, owner.accessToken()).body().get("status").asText())
                .isEqualTo("closed");
        assertThat(photoLocked(locked)).isFalse();
        assertThat(photoStatus(locked)).isEqualTo("ready");
        assertThat(room.get("canActivatePrepaid").asBoolean()).isFalse();
        assertThat(room.get("canStartSubscription").asBoolean()).isFalse();
    }

    @Test
    void theEventDateMustNotBePastAndAPrepaidRoomStaysPrepaid() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "결혼식");
        join(friend, roomId, owner);

        assertRefused(() -> prepay(roomId, "small", seoulDay(-1)), ErrorCode.VALIDATION);
        assertRefused(() -> prepay(roomId, "huge", seoulDay(1)), ErrorCode.VALIDATION);
        assertRefused(() -> prepay(roomId, "small", null), ErrorCode.VALIDATION);
        assertRefused(
                () -> planService.activatePrepaid(
                        UUID.fromString(friend.userId()), UUID.fromString(roomId), "small", seoulDay(1), Instant.now()),
                ErrorCode.FORBIDDEN);
        assertThat(roomPlan(roomId)).isEqualTo("free");

        prepay(roomId, "small", seoulDay(0));

        assertRefused(() -> prepay(roomId, "large", seoulDay(1)), ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
        assertRefused(() -> subscribe(roomId), ErrorCode.PLAN_CHANGE_NOT_ALLOWED);
    }

    @Test
    void aRoomWhoseSubscriptionEndedCanBePrepaid() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "동호회");
        subscribe(roomId);
        expireSubscription(roomId);

        prepay(roomId, "small", seoulDay(1));

        assertThat(roomPlan(roomId)).isEqualTo("prepaid");
        assertThat(coverageEndedAt(roomId)).isNull();
    }

    @Test
    void thereIsOneGatheringAndMembersCannotEndOrStartOne() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "세미나");
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);

        assertError(
                post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of()),
                409,
                "PREPAID_GATHERING_FIXED");
        assertError(post("/v1/gatherings/" + event + "/end", owner.accessToken(), null), 409, "PREPAID_GATHERING_FIXED");

        // Never closed for inactivity, only once the upload period is over.
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '10 days' WHERE id = :id")
                .param("id", UUID.fromString(event))
                .update();
        gatheringService.closeInactive(Instant.now());
        gatheringService.closeFinishedEvents(Instant.now());
        assertThat(gatheringStatus(event)).isEqualTo("open");

        setWindow(roomId, "-3 days", "-1 second");
        gatheringService.closeFinishedEvents(Instant.now());
        assertThat(gatheringStatus(event)).isEqualTo("closed");
        assertError(
                post("/v1/rooms/" + roomId + "/gatherings", owner.accessToken(), Map.of()),
                409,
                "PREPAID_GATHERING_FIXED");
    }

    @Test
    void uploadsAreTakenOnlyInsideThePeriod() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(10));
        String event = eventGathering(roomId);

        Response early = startUpload(owner, event, newHash(), "picker");
        assertError(early, 409, "UPLOAD_NOT_OPEN_YET");
        assertThat(early.body().get("message").asText()).contains("부터 올릴 수 있어요");

        setWindow(roomId, "-1 second", "1 hour");
        JsonNode photo = uploadPhoto(owner, event);
        assertThat(photo.get("locked").asBoolean()).isFalse();
        String pending = uploadFilesOnly(owner, event);
        String hash = (String) photoRow(pending).get("content_hash");

        setWindow(roomId, "-3 days", "-1 second");
        assertError(startUpload(owner, event, newHash(), "picker"), 409, "UPLOAD_PERIOD_OVER");
        // Neither a resumed start nor the completion of a started upload gets through.
        assertError(startUpload(owner, event, hash, "camera"), 409, "UPLOAD_PERIOD_OVER");
        assertError(post("/v1/photos/" + pending + "/complete", owner.accessToken(), null), 409, "UPLOAD_PERIOD_OVER");
        assertThat(photoStatus(pending)).isEqualTo("pending");
        // A photo that made it is still viewable and can be asked about again.
        assertThat(get("/v1/photos/" + photo.get("id").asText() + "/original-url", owner.accessToken()).status())
                .isEqualTo(200);
        assertThat(post("/v1/photos/" + photo.get("id").asText() + "/complete", owner.accessToken(), null).status())
                .isEqualTo(200);
        assertThat(startUpload(owner, event, (String) photoRow(photo.get("id").asText()).get("content_hash"), "camera")
                        .status())
                .isEqualTo(200);
    }

    @Test
    void theGatheringClosedByThePurchaseStillTakesUploadsForADay() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String earlier = startLimitedGathering(owner, roomId);
        seedReadyPhotos(earlier, owner, 100);
        // Under way when the creator pays.
        String pending = uploadFilesOnly(owner, earlier);
        String hash = (String) photoRow(pending).get("content_hash");

        // The event's own upload period has not begun.
        prepay(roomId, "small", seoulDay(7));

        assertThat(startUpload(owner, earlier, hash, "camera").status()).isEqualTo(200);
        assertThat(post("/v1/photos/" + pending + "/complete", owner.accessToken(), null).status()).isEqualTo(200);
        JsonNode added = uploadPhoto(owner, earlier);
        assertThat(added.get("locked").asBoolean()).isFalse();
        assertThat(photoLocked(pending)).isFalse();
        JsonNode detail = get("/v1/gatherings/" + earlier, owner.accessToken()).body();
        assertThat(Instant.parse(detail.get("importDeadline").asText()))
                .isEqualTo(Instant.parse(detail.get("endedAt").asText()).plus(Duration.ofHours(24)));
        assertThat(detail.get("photoLimit").isNull()).isTrue();
        // Not a photo of the event: the date stays movable.
        assertThat(room(owner, roomId).get("prepaid").get("canChangeEventDate").asBoolean()).isTrue();
        // The event gathering keeps its own period.
        assertError(startUpload(owner, eventGathering(roomId), newHash(), "picker"), 409, "UPLOAD_NOT_OPEN_YET");
    }

    @Test
    void anEarlierGatheringTakesNoUploadsADayAfterItEnded() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String earlier = startGathering(owner, roomId);
        prepay(roomId, "small", seoulDay(0));
        String pending = uploadFilesOnly(owner, earlier);
        String hash = (String) photoRow(pending).get("content_hash");
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '24 hours 1 second' WHERE id = :id")
                .param("id", UUID.fromString(earlier))
                .update();

        assertError(startUpload(owner, earlier, newHash(), "picker"), 409, "GATHERING_CLOSED");
        assertError(startUpload(owner, earlier, hash, "camera"), 409, "GATHERING_CLOSED");
        assertError(post("/v1/photos/" + pending + "/complete", owner.accessToken(), null), 409, "GATHERING_CLOSED");
        assertThat(photoStatus(pending)).isEqualTo("pending");
    }

    @Test
    void theSafetyCapsCountUploadsIntoAnEarlierGathering() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String earlier = startGathering(owner, roomId);
        seedReadyPhotos(earlier, owner, 299);
        prepay(roomId, "small", seoulDay(7));
        String last = uploadFilesOnly(owner, earlier);
        String over = uploadFilesOnly(owner, earlier);

        assertThat(post("/v1/photos/" + last + "/complete", owner.accessToken(), null).status()).isEqualTo(200);
        assertError(post("/v1/photos/" + over + "/complete", owner.accessToken(), null), 409, "UPLOADER_PHOTO_CAP");
        assertThat(photoStatus(over)).isEqualTo("removed");
        assertError(startUpload(owner, earlier, newHash(), "picker"), 409, "UPLOADER_PHOTO_CAP");
    }

    @Test
    void theCreatorMovesTheEventWhileNoPhotoWasUploaded() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "결혼식");
        join(friend, roomId, owner);
        prepay(roomId, "small", seoulDay(1));
        String code = createInvite(owner, roomId);
        String path = "/v1/rooms/" + roomId + "/event-date";
        LocalDate moved = seoulDay(40);

        assertError(put(path, friend.accessToken(), Map.of("eventDate", moved.toString())), 403, "FORBIDDEN");
        assertError(put(path, owner.accessToken(), Map.of("eventDate", seoulDay(-1).toString())), 400, "VALIDATION");
        assertError(put(path, owner.accessToken(), Map.of("eventDate", "soon")), 400, "VALIDATION");
        assertError(put(path, owner.accessToken(), Map.of()), 400, "VALIDATION");
        Response changed = put(path, owner.accessToken(), Map.of("eventDate", moved.toString()));

        assertThat(changed.status()).isEqualTo(200);
        assertDates(changed.body().get("prepaid"), moved);
        assertThat(Instant.parse(get("/v1/rooms/" + roomId + "/invite", owner.accessToken())
                        .body().get("expiresAt").asText()))
                .isEqualTo(Instant.parse(changed.body().get("prepaid").get("keepUntil").asText()));
        assertThat(get("/v1/rooms/" + roomId + "/invite", owner.accessToken()).body().get("code").asText())
                .isEqualTo(code);

        // The event day itself is not the limit: only a photo is.
        assertThat(put(path, owner.accessToken(), Map.of("eventDate", seoulDay(0).toString())).status())
                .isEqualTo(200);
        assertThat(put(path, owner.accessToken(), Map.of("eventDate", moved.toString())).status())
                .isEqualTo(200);

        String freeRoom = createRoom(owner, "무료 방");
        assertError(
                put("/v1/rooms/" + freeRoom + "/event-date", owner.accessToken(), Map.of("eventDate", moved.toString())),
                409,
                "PLAN_CHANGE_NOT_ALLOWED");
    }

    @Test
    void theFirstCompletedPhotoFixesTheEventDate() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        // A photo from before the room was prepaid does not count.
        seedReadyPhotos(startGathering(owner, roomId), owner, 1);
        prepay(roomId, "small", seoulDay(0));
        String path = "/v1/rooms/" + roomId + "/event-date";
        String event = eventGathering(roomId);
        // Neither does an upload that was never completed, waiting or taken out again.
        uploadFilesOnly(owner, event);
        String dropped = uploadFilesOnly(owner, event);
        assertThat(delete("/v1/photos/" + dropped, owner.accessToken(), null).status()).isEqualTo(204);
        assertThat(room(owner, roomId).get("prepaid").get("canChangeEventDate").asBoolean()).isTrue();
        assertThat(put(path, owner.accessToken(), Map.of("eventDate", seoulDay(0).toString())).status())
                .isEqualTo(200);

        String photoId = uploadPhoto(owner, event).get("id").asText();

        assertThat(room(owner, roomId).get("prepaid").get("canChangeEventDate").asBoolean()).isFalse();
        Response refused = put(path, owner.accessToken(), Map.of("eventDate", seoulDay(30).toString()));
        assertError(refused, 409, "EVENT_DATE_LOCKED");
        assertThat(refused.body().get("message").asText()).isEqualTo("사진이 올라온 뒤에는 행사 날짜를 바꿀 수 없어요");
        assertThat(room(owner, roomId).get("prepaid").get("eventDate").asText()).isEqualTo(seoulDay(0).toString());

        // Taking the photo out does not open it again.
        assertThat(delete("/v1/photos/" + photoId, owner.accessToken(), null).status()).isEqualTo(204);
        assertThat(room(owner, roomId).get("prepaid").get("canChangeEventDate").asBoolean()).isFalse();
        assertError(
                put(path, owner.accessToken(), Map.of("eventDate", seoulDay(30).toString())), 409, "EVENT_DATE_LOCKED");
    }

    @Test
    void movingAnEventThatPassedWithoutPhotosOpensItAgain() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        planService.moveEventDateForPreview(uuid(owner.userId()), uuid(roomId), seoulDay(-30), Instant.now());
        gatheringService.closeFinishedEvents(Instant.now());
        assertThat(gatheringStatus(event)).isEqualTo("closed");

        Response changed = put(
                "/v1/rooms/" + roomId + "/event-date", owner.accessToken(), Map.of("eventDate", seoulDay(0).toString()));

        assertThat(changed.status()).isEqualTo(200);
        assertThat(gatheringStatus(event)).isEqualTo("open");
        uploadPhoto(owner, event);
    }

    @Test
    void aDateChangeWaitingForACompletionSeesItsPhoto() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        // The day before: uploads are open already.
        prepay(roomId, "small", seoulDay(1));
        String photoId = uploadFilesOnly(owner, eventGathering(roomId));

        // What a completion does while it holds the room.
        Response changed = whileLocked(
                "SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE",
                uuid(roomId),
                () -> put(
                        "/v1/rooms/" + roomId + "/event-date",
                        owner.accessToken(),
                        Map.of("eventDate", seoulDay(30).toString())),
                () -> jdbc.sql("UPDATE photos SET status = 'ready', uploaded_at = now() WHERE id = :id")
                        .param("id", uuid(photoId))
                        .update());

        assertError(changed, 409, "EVENT_DATE_LOCKED");
        assertThat(room(owner, roomId).get("prepaid").get("eventDate").asText()).isEqualTo(seoulDay(1).toString());
    }

    @Test
    void aCompletionAndADateChangeCannotBothWin() throws Exception {
        for (int round = 0; round < 5; round++) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "결혼식");
            // The day before: uploads are open already.
            prepay(roomId, "small", seoulDay(1));
            String photoId = uploadFilesOnly(owner, eventGathering(roomId));
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            // A head start of the completion that grows by round, so that either side gets to win.
            long headStart = round * 25L;
            Future<Response> completed = pool.submit(() -> {
                go.await();
                return post("/v1/photos/" + photoId + "/complete", owner.accessToken(), null);
            });
            Future<Response> changed = pool.submit(() -> {
                go.await();
                sleep(headStart);
                return put(
                        "/v1/rooms/" + roomId + "/event-date",
                        owner.accessToken(),
                        Map.of("eventDate", seoulDay(30).toString()));
            });
            go.countDown();

            if (changed.get().status() == 200) {
                assertError(completed.get(), 409, "UPLOAD_NOT_OPEN_YET");
                assertThat(photoStatus(photoId)).isEqualTo("pending");
            } else {
                assertError(changed.get(), 409, "EVENT_DATE_LOCKED");
                assertThat(completed.get().status()).isEqualTo(200);
                assertThat(photoStatus(photoId)).isEqualTo("ready");
            }
            pool.shutdown();
        }
    }

    @Test
    void theRoomsLinkLastsUntilThePhotosAreDeleted() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        String before = createInvite(owner, roomId);
        String replaced = before;
        before = createInvite(owner, roomId);

        prepay(roomId, "small", seoulDay(30));

        Instant until = Instant.parse(room(owner, roomId).get("prepaid").get("keepUntil").asText());
        Response current = get("/v1/rooms/" + roomId + "/invite", owner.accessToken());
        assertThat(current.body().get("code").asText()).isEqualTo(before);
        assertThat(Instant.parse(current.body().get("expiresAt").asText())).isEqualTo(until);
        assertThat(get("/v1/invites/" + replaced, null).body().get("valid").asBoolean()).isFalse();
        Response fresh = post("/v1/rooms/" + roomId + "/invites", owner.accessToken(), null);
        assertThat(Instant.parse(fresh.body().get("expiresAt").asText())).isEqualTo(until);

        // After the upload period people still come in with the link, to look and download.
        setWindow(roomId, "-3 days", "-1 second");
        String code = fresh.body().get("code").asText();
        assertThat(get("/v1/invites/" + code, null).body().get("valid").asBoolean()).isTrue();
        Session late = newUser("늦게 온 하객");
        assertThat(post("/v1/invites/" + code + "/accept", late.accessToken(), null).status()).isEqualTo(200);

        // Once the photos are gone the link is over and no new one can be made.
        jdbc.sql("UPDATE rooms SET keep_until = now() - interval '1 second' WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        jdbc.sql("UPDATE invites SET expires_at = now() - interval '1 second' WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
        assertError(get("/v1/rooms/" + roomId + "/invite", owner.accessToken()), 410, "INVITE_INVALID");
        assertError(post("/v1/rooms/" + roomId + "/invites", owner.accessToken(), null), 410, "INVITE_INVALID");
    }

    @Test
    void thePerUploaderCapRefusesAndCleansUp() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "결혼식");
        join(friend, roomId, owner);
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        seedReadyPhotos(event, owner, 299);
        String last = uploadFilesOnly(owner, event);
        String over = uploadFilesOnly(owner, event);

        assertThat(post("/v1/photos/" + last + "/complete", owner.accessToken(), null).status()).isEqualTo(200);
        assertError(post("/v1/photos/" + over + "/complete", owner.accessToken(), null), 409, "UPLOADER_PHOTO_CAP");

        assertThat(photoStatus(over)).isEqualTo("removed");
        assertThat(queuedDeletions(over)).isEqualTo(3);
        assertThat(queuedDeletions(last)).isZero();
        assertThat(get("/v1/gatherings/" + event, owner.accessToken()).body().get("photoCount").asInt())
                .isEqualTo(300);
        // Refused early at the start, without a row.
        int rows = photoRows(roomId);
        assertError(startUpload(owner, event, newHash(), "picker"), 409, "UPLOADER_PHOTO_CAP");
        assertThat(photoRows(roomId)).isEqualTo(rows);
        // Somebody else has room of their own, and a removed photo frees a place.
        uploadPhoto(friend, event);
        delete("/v1/photos/" + last, owner.accessToken(), null);
        uploadPhoto(owner, event);
    }

    @Test
    void theRoomCapCountsEveryParticipantAndGathering() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "컨퍼런스");
        join(friend, roomId, owner);
        String earlier = startGathering(owner, roomId);
        seedReadyPhotos(earlier, owner, 5000);
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        seedReadyPhotos(event, owner, 4999);
        String last = uploadFilesOnly(friend, event);
        String over = uploadFilesOnly(friend, event);

        assertThat(post("/v1/photos/" + last + "/complete", friend.accessToken(), null).status()).isEqualTo(200);
        assertError(post("/v1/photos/" + over + "/complete", friend.accessToken(), null), 409, "ROOM_PHOTO_CAP");

        assertThat(photoStatus(over)).isEqualTo("removed");
        assertThat(queuedDeletions(over)).isEqualTo(3);
        assertError(startUpload(friend, event, newHash(), "picker"), 409, "ROOM_PHOTO_CAP");
    }

    @Test
    void uploadsFinishingTogetherAtTheCapAreJudgedOneAtATime() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "컨퍼런스");
        join(friend, roomId, owner);
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        // The owner is two below their own cap; the friend is nowhere near theirs.
        seedReadyPhotos(event, owner, 298);
        List<Session> uploaders = List.of(owner, friend, owner, friend, owner, owner);
        List<String> photoIds = new ArrayList<>();
        for (Session uploader : uploaders) {
            photoIds.add(uploadFilesOnly(uploader, event));
        }

        List<Integer> statuses = completeTogether(uploaders, photoIds);

        assertThat(statuses).filteredOn(status -> status == 409).hasSize(2);
        assertThat(statuses).filteredOn(status -> status == 200).hasSize(4);
        assertThat(jdbc.sql("""
                                SELECT count(*) FROM photos
                                 WHERE room_id = :room AND uploader_id = :user AND status = 'ready'
                                """)
                        .param("room", UUID.fromString(roomId))
                        .param("user", UUID.fromString(owner.userId()))
                        .query(Integer.class)
                        .single())
                .isEqualTo(300);
        assertThat(photoIds.stream().filter(id -> photoStatus(id).equals("removed"))).hasSize(2);
    }

    @Test
    void twoUploadersRacingForTheLastPlaceOfTheRoom() throws Exception {
        Session owner = newUser("방장");
        Session first = newUser("첫째");
        Session second = newUser("둘째");
        String roomId = createRoom(owner, "컨퍼런스");
        join(first, roomId, owner);
        join(second, roomId, owner);
        prepay(roomId, "small", seoulDay(0));
        String event = eventGathering(roomId);
        seedReadyPhotos(event, owner, 9999);
        List<Session> uploaders = List.of(first, second);
        List<String> photoIds = List.of(uploadFilesOnly(first, event), uploadFilesOnly(second, event));

        List<Integer> statuses = completeTogether(uploaders, photoIds);

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("prepaid").get("photoCount").asInt())
                .isEqualTo(10000);
    }

    @Test
    void retentionRemovesOnlyPrepaidRoomsPastKeepUntil() throws Exception {
        Session owner = newUser("방장");
        // Past keep_until: everything goes, earlier gatherings and pending rows included.
        String dueRoom = createRoom(owner, "지난 행사");
        String earlier = startGathering(owner, dueRoom);
        String earlierPhoto = uploadPhoto(owner, earlier).get("id").asText();
        prepay(dueRoom, "small", seoulDay(0));
        String duePhoto = uploadPhoto(owner, eventGathering(dueRoom)).get("id").asText();
        String duePending = uploadFilesOnly(owner, eventGathering(dueRoom));
        setKeepUntil(dueRoom, "-1 second");
        // Not yet due.
        String notDueRoom = createRoom(owner, "보관 중인 행사");
        prepay(notDueRoom, "small", seoulDay(0));
        String notDuePhoto = uploadPhoto(owner, eventGathering(notDueRoom)).get("id").asText();
        setKeepUntil(notDueRoom, "1 minute");
        // Never a free or a subscribed room, however old.
        String freeRoom = createRoom(owner, "무료 방");
        String freePhoto = uploadPhoto(owner, startGathering(owner, freeRoom)).get("id").asText();
        String subscribedRoom = createRoom(owner, "구독 방");
        String subscribedPhoto = uploadPhoto(owner, startGathering(owner, subscribedRoom)).get("id").asText();
        subscribe(subscribedRoom);
        Instant farFuture = Instant.now().plus(Duration.ofDays(1));

        assertThat(remover.findRoomsPastKeepUntil(farFuture))
                .contains(UUID.fromString(dueRoom), UUID.fromString(notDueRoom))
                .doesNotContain(UUID.fromString(freeRoom), UUID.fromString(subscribedRoom));
        assertThat(remover.removeRoomPastKeepUntil(UUID.fromString(freeRoom), farFuture)).isZero();
        assertThat(remover.removeRoomPastKeepUntil(UUID.fromString(subscribedRoom), farFuture)).isZero();
        assertThat(remover.removeRoomPastKeepUntil(UUID.fromString(notDueRoom), Instant.now())).isZero();

        dailyJobs.removePhotosPastKeepUntil(Instant.now());

        for (String id : List.of(earlierPhoto, duePhoto, duePending)) {
            assertThat(photoStatus(id)).isEqualTo("removed");
            assertThat(queuedDeletions(id)).isEqualTo(3);
        }
        for (String id : List.of(notDuePhoto, freePhoto, subscribedPhoto)) {
            assertThat(photoStatus(id)).isEqualTo("ready");
            assertThat(queuedDeletions(id)).isZero();
        }
        assertThat(get("/v1/gatherings/" + earlier, owner.accessToken()).body().get("photoCount").asInt())
                .isZero();
    }

    @Test
    void movingTheEventAfterTheJobFoundTheRoomKeepsItsPhotos() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID id = UUID.fromString(roomId);
        prepay(roomId, "small", seoulDay(0));
        String photoId = uploadPhoto(owner, eventGathering(roomId)).get("id").asText();
        planService.moveEventDateForPreview(UUID.fromString(owner.userId()), id, seoulDay(-200), Instant.now());
        Instant now = Instant.now();
        assertThat(remover.findRoomsPastKeepUntil(now)).contains(id);

        planService.moveEventDateForPreview(UUID.fromString(owner.userId()), id, seoulDay(5), now);

        assertThat(remover.removeRoomPastKeepUntil(id, now)).isZero();
        assertThat(remover.findRoomsPastKeepUntil(now)).doesNotContain(id);
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedDeletions(photoId)).isZero();
    }

    @Test
    void aDateChangeMovesTheDeletionDate() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        UUID id = UUID.fromString(roomId);
        String photoId = uploadPhoto(owner, startGathering(owner, roomId)).get("id").asText();
        prepay(roomId, "small", seoulDay(5));
        Instant oldKeepUntil = seoulDay(5 + 16).atStartOfDay(TestClock.SEOUL).toInstant().plus(Duration.ofDays(90));

        planService.changeEventDate(UUID.fromString(owner.userId()), id, seoulDay(60), Instant.now());

        // Due under the old date, not under the new one.
        assertThat(remover.removeRoomPastKeepUntil(id, oldKeepUntil.plusSeconds(1))).isZero();
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        Instant newKeepUntil = seoulDay(60 + 16).atStartOfDay(TestClock.SEOUL).toInstant().plus(Duration.ofDays(90));
        assertThat(remover.removeRoomPastKeepUntil(id, newKeepUntil.minusSeconds(1))).isZero();
        assertThat(remover.removeRoomPastKeepUntil(id, newKeepUntil)).isEqualTo(1);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
    }

    @Test
    void theEventMayBeAtMostAYearAhead() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");

        assertRefused(() -> prepay(roomId, "small", seoulDay(366)), ErrorCode.VALIDATION);
        assertRefused(() -> prepay(roomId, "small", LocalDate.of(9999, 1, 1)), ErrorCode.VALIDATION);
        assertThat(roomPlan(roomId)).isEqualTo("free");
        prepay(roomId, "small", seoulDay(365));

        String path = "/v1/rooms/" + roomId + "/event-date";
        Response refused = put(path, owner.accessToken(), Map.of("eventDate", seoulDay(366).toString()));
        assertError(refused, 400, "VALIDATION");
        assertThat(refused.body().get("message").asText()).isEqualTo("행사 날짜는 1년 안으로 정해 주세요.");
        assertThat(put(path, owner.accessToken(), Map.of("eventDate", seoulDay(1).toString())).status())
                .isEqualTo(200);
        assertThat(put(path, owner.accessToken(), Map.of("eventDate", seoulDay(365).toString())).status())
                .isEqualTo(200);
    }

    private void assertDates(JsonNode prepaid, LocalDate eventDate) {
        Instant from = eventDate.minusDays(1).atStartOfDay(TestClock.SEOUL).toInstant();
        Instant until = eventDate.plusDays(16).atStartOfDay(TestClock.SEOUL).toInstant();
        assertThat(Instant.parse(prepaid.get("uploadFrom").asText())).isEqualTo(from);
        assertThat(Instant.parse(prepaid.get("uploadUntil").asText())).isEqualTo(until);
        assertThat(Instant.parse(prepaid.get("keepUntil").asText())).isEqualTo(until.plus(Duration.ofDays(90)));
    }

    private List<Integer> completeTogether(List<Session> uploaders, List<String> photoIds) throws Exception {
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
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> result : results) {
            statuses.add(result.get());
        }
        pool.shutdown();
        return statuses;
    }

    /** Moves the upload period. The intervals are test constants. */
    private void setWindow(String roomId, String from, String until) {
        jdbc.sql("UPDATE rooms SET upload_from = now() + interval '" + from + "', upload_until = now() + interval '"
                        + until + "' WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }

    private void setKeepUntil(String roomId, String fromNow) {
        jdbc.sql("UPDATE rooms SET keep_until = now() + interval '" + fromNow + "' WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }

    private String gatheringStatus(String gatheringId) {
        return jdbc.sql("SELECT status FROM gatherings WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .query(String.class)
                .single();
    }

    private int photoRows(String roomId) {
        return jdbc.sql("SELECT count(*) FROM photos WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .query(Integer.class)
                .single();
    }

    private JsonNode room(Session user, String roomId) throws Exception {
        return get("/v1/rooms/" + roomId, user.accessToken()).body();
    }

    private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo(code));
    }
}
