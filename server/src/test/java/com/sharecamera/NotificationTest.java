package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.config.AppProperties;
import com.sharecamera.photo.DailyPhotoJobs;
import com.sharecamera.push.NewPhotoBatcher;
import com.sharecamera.push.PushMessage;
import com.sharecamera.push.QuietHours;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.support.CronExpression;

/** The notification kinds and the per-room switches, one per kind. Pushes are recorded instead of sent to FCM. */
class NotificationTest extends IntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    @Autowired
    NewPhotoBatcher batcher;

    @Autowired
    DailyPhotoJobs dailyJobs;

    @Autowired
    AppProperties properties;

    @Autowired
    QuietHours quietHours;

    @Test
    void notificationSwitchesArePerMemberAndPerRoom() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session outsider = newUser("외부인");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);

        // Both are on by default.
        Response detail = get("/v1/rooms/" + roomId, friend.accessToken());
        assertThat(detail.body().get("notifications").get("gathering").asBoolean()).isTrue();
        assertThat(detail.body().get("notifications").get("newPhoto").asBoolean()).isTrue();
        assertThat(detail.body().get("notifications").get("limit").asBoolean()).isTrue();
        assertThat(detail.body().get("notifications").get("lockedExpiring").asBoolean()).isTrue();
        assertThat(detail.body().get("notifications").get("summary").asBoolean()).isTrue();
        assertThat(detail.body().get("notifications").get("reminder").asBoolean()).isTrue();

        Response changed = patch("/v1/rooms/" + roomId + "/notifications", friend.accessToken(), Map.of("newPhoto", false));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(changed.body().get("gathering").asBoolean()).isTrue();
        assertThat(changed.body().get("newPhoto").asBoolean()).isFalse();

        Response both = patch(
                "/v1/rooms/" + roomId + "/notifications",
                friend.accessToken(),
                Map.of("gathering", false, "newPhoto", true));
        assertThat(both.body().get("gathering").asBoolean()).isFalse();
        assertThat(both.body().get("newPhoto").asBoolean()).isTrue();
        assertThat(get("/v1/rooms/" + roomId, friend.accessToken()).body().get("notifications").get("gathering").asBoolean())
                .isFalse();
        // Another member's switches are their own.
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("notifications").get("gathering").asBoolean())
                .isTrue();

        // Every kind has its own switch; fields left out stay as they are.
        Response kinds = patch(
                "/v1/rooms/" + roomId + "/notifications", friend.accessToken(), Map.of("limit", false, "lockedExpiring", false));
        assertThat(kinds.status()).isEqualTo(200);
        assertThat(kinds.body().get("gathering").asBoolean()).isFalse();
        assertThat(kinds.body().get("newPhoto").asBoolean()).isTrue();
        assertThat(kinds.body().get("limit").asBoolean()).isFalse();
        assertThat(kinds.body().get("lockedExpiring").asBoolean()).isFalse();
        Response limitBack = patch("/v1/rooms/" + roomId + "/notifications", friend.accessToken(), Map.of("limit", true));
        assertThat(limitBack.body().get("limit").asBoolean()).isTrue();
        assertThat(limitBack.body().get("lockedExpiring").asBoolean()).isFalse();
        JsonNode stored = get("/v1/rooms/" + roomId, friend.accessToken()).body().get("notifications");
        assertThat(stored.get("limit").asBoolean()).isTrue();
        assertThat(stored.get("lockedExpiring").asBoolean()).isFalse();

        Response summaryOff = patch("/v1/rooms/" + roomId + "/notifications", friend.accessToken(), Map.of("summary", false));
        assertThat(summaryOff.status()).isEqualTo(200);
        assertThat(summaryOff.body().get("summary").asBoolean()).isFalse();
        assertThat(summaryOff.body().get("reminder").asBoolean()).isTrue();
        assertThat(summaryOff.body().get("limit").asBoolean()).isTrue();
        Response reminderOff = patch(
                "/v1/rooms/" + roomId + "/notifications", friend.accessToken(), Map.of("summary", true, "reminder", false));
        assertThat(reminderOff.body().get("summary").asBoolean()).isTrue();
        assertThat(reminderOff.body().get("reminder").asBoolean()).isFalse();
        stored = get("/v1/rooms/" + roomId, friend.accessToken()).body().get("notifications");
        assertThat(stored.get("summary").asBoolean()).isTrue();
        assertThat(stored.get("reminder").asBoolean()).isFalse();
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("notifications").get("reminder").asBoolean())
                .isTrue();

        assertError(patch("/v1/rooms/" + roomId + "/notifications", outsider.accessToken(), Map.of("gathering", false)), 403, "FORBIDDEN");
    }

    @Test
    void theLimitWarningAndTheDeletionNoticeCanBeSwitchedOff() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(muted, roomId, owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("limit", false, "lockedExpiring", false));
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 79);
        uploadPhoto(owner, gatheringId);
        seedReadyPhotos(gatheringId, owner, 20);
        String locked = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(photoLocked(locked)).isTrue();
        Instant now = Instant.now();
        setLockExpiry(locked, now.plus(Duration.ofHours(60)));

        dailyJobs.notifyLockedPhotosExpiring(now);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken))
                .contains("limit_approaching", "locked_expiring"));
        // Sent on one thread in order, so by now the muted member would have had both.
        assertThat(pushes.kindsTo(mutedToken)).doesNotContain("limit_approaching", "locked_expiring");
        // Other kinds still reach the member.
        assertThat(pushes.kindsTo(mutedToken)).contains("gathering_started");
    }

    @Test
    void theRoomIsToldOnceBeforeTheGraceAfterItsCoverageEndedIsOver() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(muted, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        // The deletion notice ("삭제 예정") switch covers this kind too.
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("lockedExpiring", false));
        String gatheringId = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        // A room without any photo has nothing to lose and is not notified.
        String emptyRoom = createRoom(owner, "빈 방");
        String storeRef = subscribe(owner, roomId);
        Instant now = Instant.now();
        assertThat(dailyJobs.notifyGraceEnding(now)).isZero();

        // The only subscriber's period ends: both rooms stop being subscribed rooms.
        webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), owner.userId(), storeRef, null));
        assertThat(coverageEndedAt(roomId)).isNotNull();
        assertThat(coverageEndedAt(emptyRoom)).isNotNull();

        // Configured grace is 30 days and the notice 3 days: 26 days after the end is too early.
        setCoverageEndedAgo(roomId, "26 days");
        setCoverageEndedAgo(emptyRoom, "28 days");
        assertThat(dailyJobs.notifyGraceEnding(now)).isZero();

        setCoverageEndedAgo(roomId, "28 days");
        assertThat(dailyJobs.notifyGraceEnding(now)).isEqualTo(1);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken)).contains("grace_expiring"));
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(ownerToken)).contains("grace_expiring"));
        PushMessage message = pushes.to(friendToken).stream()
                .filter(m -> m.data().get("kind").equals("grace_expiring"))
                .findFirst()
                .orElseThrow();
        assertThat(message.title()).isEqualTo("우리 방");
        assertThat(message.body()).contains("3일").contains("삭제");
        assertThat(message.data()).containsEntry("roomId", roomId).doesNotContainKey("gatheringId");
        assertThat(pushes.kindsTo(mutedToken)).doesNotContain("grace_expiring");

        // The next daily runs do not repeat it, and announcing removes nothing.
        assertThat(dailyJobs.notifyGraceEnding(now.plus(Duration.ofDays(1)))).isZero();
        assertThat(pushes.kindsTo(friendToken).stream().filter("grace_expiring"::equals)).hasSize(1);
        assertThat(photoStatus(photoId)).isEqualTo("ready");

        // Covered again and ended again: a new coverage end with its own notice.
        subscribe(friend, roomId);
        assertThat(coverageEndedAt(roomId)).isNull();
        assertThat(dailyJobs.notifyGraceEnding(now)).isZero();
        assertThat(post("/v1/rooms/" + roomId + "/leave", friend.accessToken(), null).status()).isEqualTo(204);
        setCoverageEndedAgo(roomId, "28 days");
        assertThat(dailyJobs.notifyGraceEnding(now)).isEqualTo(1);
    }

    @Test
    void gatheringStartNotifiesTheOtherMembersWhoWantIt() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        Session left = newUser("나간 친구");
        String roomId = createRoom(owner, "주말 모임방");
        join(friend, roomId, owner);
        join(muted, roomId, owner);
        join(left, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        String leftToken = registerDevice(left);
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("gathering", false));
        post("/v1/rooms/" + roomId + "/leave", left.accessToken(), null);

        String gatheringId = startGathering(owner, roomId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.to(friendToken)).hasSize(1));
        PushMessage message = pushes.to(friendToken).get(0);
        assertThat(message.title()).isEqualTo("주말 모임방");
        assertThat(message.body()).contains("방장").contains("모임을 시작");
        assertThat(message.data())
                .containsEntry("kind", "gathering_started")
                .containsEntry("roomId", roomId)
                .containsEntry("gatheringId", gatheringId);
        // Not the person who started it, not a member who switched it off, not a former member.
        assertThat(pushes.to(ownerToken)).isEmpty();
        assertThat(pushes.to(mutedToken)).isEmpty();
        assertThat(pushes.to(leftToken)).isEmpty();
    }

    @Test
    void newPhotosAreAnnouncedOncePerBatchNotOncePerPhoto() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        Session blocker = newUser("차단한 친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(muted, roomId, owner);
        join(blocker, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        String blockerToken = registerDevice(blocker);
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("newPhoto", false));
        put("/v1/blocks/" + owner.userId(), blocker.accessToken(), null);
        String gatheringId = startGathering(owner, roomId);
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken)).contains("gathering_started"));

        uploadPhoto(owner, gatheringId);
        uploadPhoto(owner, gatheringId);
        // Configured quiet period is 1 minute: nothing is sent while photos keep coming.
        batcher.flush(Instant.now().plusSeconds(30));
        uploadPhoto(owner, gatheringId);
        uploadPhoto(friend, gatheringId);
        batcher.flush(Instant.now().plusSeconds(61));
        // A later flush has nothing left to send.
        batcher.flush(Instant.now().plusSeconds(600));

        await().atMost(WAIT).untilAsserted(() -> assertThat(newPhotoBodies(friendToken)).hasSize(1));
        await().atMost(WAIT).untilAsserted(() -> assertThat(newPhotoBodies(ownerToken)).hasSize(1));
        await().atMost(WAIT).untilAsserted(() -> assertThat(newPhotoBodies(blockerToken)).hasSize(1));
        // Each member hears about other people's photos only.
        assertThat(newPhotoBodies(friendToken)).containsExactly("새 사진 3장이 올라왔어요.");
        assertThat(newPhotoBodies(ownerToken)).containsExactly("새 사진 1장이 올라왔어요.");
        // Photos of a blocked person are not announced to the blocker.
        assertThat(newPhotoBodies(blockerToken)).containsExactly("새 사진 1장이 올라왔어요.");
        assertThat(newPhotoBodies(mutedToken)).isEmpty();
        assertThat(pushes.to(friendToken).stream()
                        .filter(m -> m.data().get("kind").equals("new_photos"))
                        .findFirst()
                        .orElseThrow()
                        .data())
                .containsEntry("gatheringId", gatheringId)
                .containsEntry("roomId", roomId);
    }

    @Test
    void aSteadyStreamOfPhotosIsStillAnnouncedAfterTheMaximumDelay() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String gatheringId = startGathering(owner, roomId);
        Instant start = Instant.now();
        UUID gathering = UUID.fromString(gatheringId);
        UUID uploader = UUID.fromString(owner.userId());

        // One photo every 30 seconds never leaves a quiet minute; configured maximum delay is 5 minutes.
        for (int i = 0; i <= 9; i++) {
            batcher.photoReady(gathering, uploader, start.plusSeconds(30L * i));
            batcher.flush(start.plusSeconds(30L * i + 1));
        }
        assertThat(newPhotoBodies(friendToken)).isEmpty();
        batcher.photoReady(gathering, uploader, start.plusSeconds(300));
        batcher.flush(start.plusSeconds(301));

        await().atMost(WAIT).untilAsserted(() -> assertThat(newPhotoBodies(friendToken)).containsExactly("새 사진 11장이 올라왔어요."));
    }

    @Test
    void theRoomIsWarnedOnceWhenAGatheringGetsCloseToTheLimit() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String gatheringId = startLimitedGathering(owner, roomId);
        // Configured warning point is 80 photos.
        seedReadyPhotos(gatheringId, owner, 78);

        uploadPhoto(owner, gatheringId);
        uploadPhoto(owner, gatheringId);
        uploadPhoto(owner, gatheringId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken)).contains("limit_approaching"));
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(ownerToken)).contains("limit_approaching"));
        assertThat(pushes.kindsTo(friendToken).stream().filter("limit_approaching"::equals)).hasSize(1);
        PushMessage message = pushes.to(friendToken).stream()
                .filter(m -> m.data().get("kind").equals("limit_approaching"))
                .findFirst()
                .orElseThrow();
        assertThat(message.body()).contains("80").contains("100");
    }

    @Test
    void noLimitWarningWhereNoLimitApplies() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        // The room's first gathering is exempt.
        String exemptGathering = startGathering(owner, roomId);
        seedReadyPhotos(exemptGathering, owner, 79);
        uploadPhoto(owner, exemptGathering);
        endGathering(owner, exemptGathering);
        // A subscribed room has no limit either.
        subscribe(owner, roomId);
        String subscribedGathering = startGathering(owner, roomId);
        seedReadyPhotos(subscribedGathering, owner, 79);
        uploadPhoto(owner, subscribedGathering);

        // The second "gathering started" push is queued after both uploads, on the same single sender thread.
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken).stream().filter("gathering_started"::equals)).hasSize(2));
        String marker = startGathering(owner, createRoomWith(owner, friend));
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken).stream().filter("gathering_started"::equals)).hasSize(3));
        assertThat(marker).isNotBlank();
        assertThat(pushes.kindsTo(friendToken)).doesNotContain("limit_approaching");
    }

    @Test
    void lockedPhotosAreAnnouncedThreeDaysBeforeTheyAreDeleted() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String ownerToken = registerDevice(owner);
        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        String inWindowOne = uploadPhoto(owner, gatheringId).get("id").asText();
        String inWindowTwo = uploadPhoto(friend, gatheringId).get("id").asText();
        String tooEarly = uploadPhoto(owner, gatheringId).get("id").asText();
        String alreadyAnnounced = uploadPhoto(owner, gatheringId).get("id").asText();
        Instant now = Instant.now();
        // Configured notice is 3 days; the daily run covers removal dates between 2 and 3 days ahead.
        setLockExpiry(inWindowOne, now.plus(Duration.ofHours(71)));
        setLockExpiry(inWindowTwo, now.plus(Duration.ofHours(49)));
        setLockExpiry(tooEarly, now.plus(Duration.ofHours(73)));
        setLockExpiry(alreadyAnnounced, now.plus(Duration.ofHours(47)));

        dailyJobs.notifyLockedPhotosExpiring(now);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken)).contains("locked_expiring"));
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(ownerToken)).contains("locked_expiring"));
        PushMessage message = pushes.to(friendToken).stream()
                .filter(m -> m.data().get("kind").equals("locked_expiring"))
                .findFirst()
                .orElseThrow();
        assertThat(message.body()).contains("잠긴 사진 2장").contains("3일");
        assertThat(message.data()).containsEntry("roomId", roomId);
        // Announcing changes nothing about the photos.
        assertThat(photoStatus(inWindowOne)).isEqualTo("ready");
        assertThat(photoLocked(inWindowOne)).isTrue();
    }

    @Test
    void theNightlyCleanUpSendsNoPushAndTheDaytimeRunSendsTheDeletionNotices() throws Exception {
        Session owner = newUser("방장");
        Session subscriber = newUser("구독하던 친구");
        Session friend = newUser("친구");
        String friendToken = registerDevice(friend);
        // A room with a locked photo that is removed within the notice period.
        String lockedRoom = createRoom(owner, "잠긴 방");
        join(friend, lockedRoom, owner);
        String limited = startLimitedGathering(owner, lockedRoom);
        seedReadyPhotos(limited, owner, 100);
        String locked = uploadPhoto(owner, limited).get("id").asText();
        assertThat(photoLocked(locked)).isTrue();
        setLockExpiry(locked, Instant.now().plus(Duration.ofHours(60)));
        // A room whose grace period after its coverage ended is almost over.
        String graceRoom = createRoom(subscriber, "유예 방");
        join(friend, graceRoom, subscriber);
        uploadPhoto(subscriber, startGathering(subscriber, graceRoom));
        String storeRef = subscribe(subscriber, graceRoom);
        webhook(revenueCatEvent("EXPIRATION", "evt-" + UUID.randomUUID(), subscriber.userId(), storeRef, null));
        setCoverageEndedAgo(graceRoom, "28 days");

        // The 04:00 run: clean-up only.
        dailyJobs.run();

        assertThat(coverageNoticeSent(graceRoom)).isFalse();
        // Pushes are sent on one thread in order: once this later one has arrived, an earlier one would have too.
        String marker = startGathering(owner, createRoomWith(owner, friend));
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.to(friendToken))
                .anyMatch(m -> marker.equals(m.data().get("gatheringId"))));
        assertThat(pushes.kindsTo(friendToken)).doesNotContain("locked_expiring", "grace_expiring");
        // The clean-up left both alone: nothing was due for removal.
        assertThat(photoStatus(locked)).isEqualTo("ready");

        // The daytime run sends both notices, each once.
        dailyJobs.runDaytimeNotices();

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.kindsTo(friendToken))
                .contains("locked_expiring", "grace_expiring"));
        assertThat(coverageNoticeSent(graceRoom)).isTrue();
        assertThat(pushes.kindsTo(friendToken).stream().filter("locked_expiring"::equals)).hasSize(1);
        assertThat(pushes.kindsTo(friendToken).stream().filter("grace_expiring"::equals)).hasSize(1);
    }

    @Test
    void theOnceADayPushesAreScheduledOutsideTheQuietHours() {
        ZoneId zone = ZoneId.of(properties.jobs().dailyZone());
        ZonedDateTime daytimeSlot =
                CronExpression.parse(properties.jobs().daytimePushCron()).next(ZonedDateTime.now(zone));
        ZonedDateTime nightlyCleanUp =
                CronExpression.parse(properties.jobs().dailyCron()).next(ZonedDateTime.now(zone));

        assertThat(quietHours.contains(daytimeSlot.toInstant())).isFalse();
        // The clean-up does run at night, which is why it must not send anything.
        assertThat(quietHours.contains(nightlyCleanUp.toInstant())).isTrue();
    }

    @Test
    void aLoggedOutOrUnregisteredDeviceGetsNoMorePushes() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session gone = newUser("앱 지운 친구");
        Session stays = newUser("남은 친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        join(gone, roomId, owner);
        join(stays, roomId, owner);
        String friendToken = registerDevice(friend);
        String goneToken = registerDevice(gone);
        String staysToken = registerDevice(stays);

        // Logout removes only the caller's own token.
        assertThat(delete("/v1/devices", owner.accessToken(), Map.of("pushToken", friendToken)).status()).isEqualTo(204);
        assertThat(deviceCount(friendToken)).isEqualTo(1);
        assertThat(delete("/v1/devices", friend.accessToken(), Map.of("pushToken", friendToken)).status()).isEqualTo(204);
        assertThat(deviceCount(friendToken)).isZero();
        assertError(delete("/v1/devices", friend.accessToken(), Map.of()), 400, "VALIDATION");

        // The push provider says this token is no longer registered: the device is forgotten.
        pushes.unregistered.add(goneToken);
        endGathering(owner, startGathering(owner, roomId));
        await().atMost(WAIT).untilAsserted(() -> assertThat(deviceCount(goneToken)).isZero());
        startGathering(owner, roomId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.to(staysToken)).hasSize(2));
        assertThat(pushes.to(friendToken)).isEmpty();
        assertThat(pushes.to(goneToken)).hasSize(1);
    }

    private String createRoomWith(Session owner, Session member) throws Exception {
        String roomId = createRoom(owner, "표시용 방");
        join(member, roomId, owner);
        return roomId;
    }

    private List<String> newPhotoBodies(String pushToken) {
        return pushes.to(pushToken).stream()
                .filter(m -> m.data().get("kind").equals("new_photos"))
                .map(PushMessage::body)
                .toList();
    }

    private boolean coverageNoticeSent(String roomId) {
        return jdbc.sql("SELECT coverage_notice_sent_at IS NOT NULL FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query(Boolean.class)
                .single();
    }

    private int deviceCount(String pushToken) {
        return jdbc.sql("SELECT count(*) FROM devices WHERE push_token = :token")
                .param("token", pushToken)
                .query(Integer.class)
                .single();
    }

    private void setLockExpiry(String photoId, Instant at) {
        jdbc.sql("UPDATE photos SET lock_expires_at = :at WHERE id = :id")
                .param("at", at.atOffset(java.time.ZoneOffset.UTC))
                .param("id", UUID.fromString(photoId))
                .update();
    }
}
