package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sharecamera.gathering.GatheringAutoCloseJob;
import com.sharecamera.gathering.GatheringNotifier;
import com.sharecamera.push.PushMessage;
import com.sharecamera.push.QuietHours;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The summary after a gathering ended and the nudge to meet again: who gets them, that each
 * goes out once, and that neither goes out at night. Configured: quiet hours 22:00 to 09:00
 * in Seoul, nudge after 21 days, a summary is dropped 24 hours after the end.
 */
class GatheringPushTest extends IntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final Duration DAY = Duration.ofDays(1);

    @Autowired
    GatheringNotifier notifier;

    @Autowired
    GatheringAutoCloseJob autoCloseJob;

    @Autowired
    QuietHours quietHours;

    @AfterEach
    void backToNoon() {
        clock.reset();
    }

    // ---- summary

    @Test
    void endingAGatheringByHandSendsItsSummaryOnce() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        Session blocker = newUser("차단한 친구");
        Session left = newUser("나간 친구");
        String roomId = createRoom(owner, "우리 방");
        for (Session member : List.of(friend, muted, blocker, left)) {
            join(member, roomId, owner);
        }
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        String blockerToken = registerDevice(blocker);
        String leftToken = registerDevice(left);
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("summary", false));
        put("/v1/blocks/" + owner.userId(), blocker.accessToken(), null);
        post("/v1/rooms/" + roomId + "/leave", left.accessToken(), null);
        String gatheringId = startNamedGathering(owner, roomId, "성수 브런치");
        uploadPhoto(owner, gatheringId);
        uploadPhoto(owner, gatheringId);
        uploadPhoto(friend, gatheringId);
        String removed = uploadPhoto(friend, gatheringId).get("id").asText();
        assertThat(delete("/v1/photos/" + removed, friend.accessToken(), null).status()).isEqualTo(204);
        assertThat(summarySent(gatheringId)).isFalse();

        endGathering(friend, gatheringId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(summaries(friendToken)).hasSize(1));
        PushMessage message = summaries(friendToken).get(0);
        assertThat(message.title()).isEqualTo("우리 방 · 성수 브런치");
        // The removed photo is not counted; nobody gave a heart.
        assertThat(message.body()).isEqualTo("사진 3장이 모였어요. 앨범에서 확인해 보세요.");
        assertThat(message.data())
                .containsEntry("kind", "gathering_summary")
                .containsEntry("roomId", roomId)
                .containsEntry("gatheringId", gatheringId);
        // Everyone in the room, also the people who took the photos and the one who ended it.
        assertThat(summaries(ownerToken)).hasSize(1);
        // Photos of a blocked person are not counted for the blocker, as in the album.
        await().atMost(WAIT).untilAsserted(() -> assertThat(summaries(blockerToken))
                .extracting(PushMessage::body)
                .containsExactly("사진 1장이 모였어요. 앨범에서 확인해 보세요."));
        assertThat(summaries(mutedToken)).isEmpty();
        assertThat(summaries(leftToken)).isEmpty();
        assertThat(summarySent(gatheringId)).isTrue();

        // Ending it again, the next job runs and the next day do not repeat it.
        endGathering(owner, gatheringId);
        notifier.sendDueSummaries(clock.instant().plus(Duration.ofMinutes(5)));
        autoCloseJob.run();
        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).hasSize(1);
        assertThat(summaries(ownerToken)).hasSize(1);
        // The switch is per kind: the muted member still hears about other things.
        assertThat(pushes.kindsTo(mutedToken)).contains("gathering_started");
    }

    @Test
    void theSummaryPointsAtTheHeartsWhenAPhotoHasOne() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String gatheringId = startGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 47);
        String photoId = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(put("/v1/photos/" + photoId + "/heart", friend.accessToken(), null).status())
                .isBetween(200, 204);

        endGathering(owner, gatheringId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(summaries(friendToken)).hasSize(1));
        assertThat(summaries(friendToken).get(0).body()).isEqualTo("사진 48장이 모였어요. 하트 많이 받은 사진을 확인해 보세요.");
    }

    @Test
    void anAutoClosedGatheringSendsItsSummaryOnce() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String gatheringId = startGathering(owner, roomId);
        uploadPhoto(owner, gatheringId);
        // Configured auto-close is 3 hours after the last photo.
        setLastActivityAgo(gatheringId, "181 minutes");

        autoCloseJob.run();

        assertThat(status(gatheringId)).isEqualTo("closed");
        await().atMost(WAIT).untilAsserted(() -> assertThat(summaries(friendToken)).hasSize(1));
        assertThat(summaries(friendToken).get(0).body()).startsWith("사진 1장이 모였어요.");
        assertThat(summaries(friendToken).get(0).data()).containsEntry("gatheringId", gatheringId);

        autoCloseJob.run();
        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).hasSize(1);
    }

    @Test
    void aGatheringWithoutPhotosSendsNoSummary() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        // Never had a photo.
        String empty = startGathering(owner, roomId);
        endGathering(owner, empty);
        // Its only photo was taken out again.
        String emptied = startGathering(owner, roomId);
        String photoId = uploadPhoto(owner, emptied).get("id").asText();
        assertThat(delete("/v1/photos/" + photoId, owner.accessToken(), null).status()).isEqualTo(204);
        endGathering(owner, emptied);

        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).isEmpty();
        assertThat(summaries(ownerToken)).isEmpty();
        // Both are settled: a photo imported later does not bring a late summary.
        assertThat(summarySent(empty)).isTrue();
        assertThat(summarySent(emptied)).isTrue();
    }

    @Test
    void aGatheringThatEndsAtNightSendsItsSummaryWhenTheQuietHoursAreOver() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String autoClosed = startNamedGathering(owner, roomId, "새벽에 닫힌 모임");
        uploadPhoto(owner, autoClosed);
        setLastActivityAgo(autoClosed, "181 minutes");
        Instant night = TestClock.todayAt(3, 0);
        clock.set(night);

        // 03:00: the job closes the gathering but holds the summary back.
        autoCloseJob.run();
        assertThat(status(autoClosed)).isEqualTo("closed");
        setEndedAt(autoClosed, night);
        // Ended by hand at night: held back as well.
        String byHand = startNamedGathering(owner, roomId, "밤에 끝낸 모임");
        uploadPhoto(friend, byHand);
        endGathering(owner, byHand);
        setEndedAt(byHand, night);

        // Still quiet one minute before the window ends; the marker in the database stays unset.
        clock.set(TestClock.todayAt(8, 59));
        autoCloseJob.run();
        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).isEmpty();
        assertThat(summarySent(autoClosed)).isFalse();
        assertThat(summarySent(byHand)).isFalse();

        // 09:00: the first run after the window sends both, and later runs send nothing more.
        clock.set(TestClock.todayAt(9, 0));
        autoCloseJob.run();
        await().atMost(WAIT).untilAsserted(() -> assertThat(summaries(friendToken)).hasSize(2));
        assertThat(summaries(friendToken)).extracting(PushMessage::title).containsExactlyInAnyOrder("우리 방 · 새벽에 닫힌 모임", "우리 방 · 밤에 끝낸 모임");
        assertThat(summarySent(autoClosed)).isTrue();
        assertThat(summarySent(byHand)).isTrue();
        clock.set(TestClock.todayAt(9, 5));
        autoCloseJob.run();
        clock.reset();
        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).hasSize(2);
    }

    @Test
    void theQuietHoursRunFromTenInTheEveningToNineInTheMorning() {
        assertThat(quietHours.contains(TestClock.todayAt(21, 59))).isFalse();
        assertThat(quietHours.contains(TestClock.todayAt(22, 0))).isTrue();
        assertThat(quietHours.contains(TestClock.todayAt(0, 0))).isTrue();
        assertThat(quietHours.contains(TestClock.todayAt(8, 59))).isTrue();
        assertThat(quietHours.contains(TestClock.todayAt(9, 0))).isFalse();
        assertThat(quietHours.contains(TestClock.todayAt(12, 0))).isFalse();
    }

    @Test
    void aSummaryThatCouldNotBeSentForADayIsDropped() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String friendToken = registerDevice(friend);
        String gatheringId = startGathering(owner, roomId);
        uploadPhoto(owner, gatheringId);
        // Ended while nothing could be sent, as when the server was down afterwards.
        clock.set(TestClock.todayAt(3, 0));
        endGathering(owner, gatheringId);
        clock.reset();
        Instant now = clock.instant();
        setEndedAt(gatheringId, now.minus(Duration.ofHours(25)));

        notifier.sendDueSummaries(now);

        awaitLaterPush(owner, friend, friendToken);
        assertThat(summaries(friendToken)).isEmpty();
        assertThat(summarySent(gatheringId)).isTrue();
    }

    // ---- nudge to meet again

    @Test
    void aRoomIsNudgedOnceWhenItHasNotMetForThreeWeeks() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        Session muted = newUser("알림 끈 친구");
        String roomId = createRoom(owner, "수요일");
        join(friend, roomId, owner);
        join(muted, roomId, owner);
        String ownerToken = registerDevice(owner);
        String friendToken = registerDevice(friend);
        String mutedToken = registerDevice(muted);
        patch("/v1/rooms/" + roomId + "/notifications", muted.accessToken(), Map.of("reminder", false));
        Instant now = clock.instant();
        endedGathering(owner, roomId, 1, now.minus(Duration.ofDays(21)).plus(Duration.ofMinutes(1)));

        // Too soon: one minute short of 21 days.
        notifier.sendDueReminders(now);
        assertThat(reminderSentAt(roomId)).isNull();

        notifier.sendDueReminders(now.plus(Duration.ofMinutes(1)));

        await().atMost(WAIT).untilAsserted(() -> assertThat(reminders(friendToken)).hasSize(1));
        PushMessage message = reminders(friendToken).get(0);
        assertThat(message.title()).isEqualTo("수요일");
        assertThat(message.body()).isEqualTo("이번 달은 언제 모여요?");
        assertThat(message.data())
                .containsEntry("kind", "gathering_reminder")
                .containsEntry("roomId", roomId)
                .doesNotContainKey("gatheringId");
        assertThat(reminders(ownerToken)).hasSize(1);
        assertThat(reminders(mutedToken)).isEmpty();
        Instant firstNudge = reminderSentAt(roomId);
        assertThat(firstNudge).isNotNull();

        // Already nudged: the following days stay silent, however long the gap gets.
        notifier.sendDueReminders(now.plus(DAY));
        notifier.sendDueReminders(now.plus(Duration.ofDays(60)));
        assertThat(reminderSentAt(roomId)).isEqualTo(firstNudge);

        // A new gathering is going on: no nudge.
        String next = startGathering(owner, roomId);
        seedReadyPhotos(next, owner, 1);
        notifier.sendDueReminders(now.plus(Duration.ofDays(60)));
        assertThat(reminderSentAt(roomId)).isEqualTo(firstNudge);

        // It ended two days after the first nudge: 21 days after that the room is nudged again.
        endGathering(owner, next);
        Instant nextEnded = now.plus(Duration.ofDays(2));
        setEndedAt(next, nextEnded);
        notifier.sendDueReminders(nextEnded.plus(Duration.ofDays(20)));
        assertThat(reminderSentAt(roomId)).isEqualTo(firstNudge);
        notifier.sendDueReminders(nextEnded.plus(Duration.ofDays(21)));
        assertThat(reminderSentAt(roomId)).isAfter(firstNudge);
        await().atMost(WAIT).untilAsserted(() -> assertThat(reminders(friendToken)).hasSize(2));
        assertThat(reminders(ownerToken)).hasSize(2);
        assertThat(reminders(mutedToken)).isEmpty();
    }

    @Test
    void roomsThatShouldNotBeNudgedAreLeftAlone() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String friendToken = registerDevice(friend);
        Instant now = clock.instant();
        Instant longAgo = now.minus(Duration.ofDays(40));

        // A gathering is open (the one before it ended long ago).
        String openRoom = createRoom(owner, "모임 중인 방");
        join(friend, openRoom, owner);
        endedGathering(owner, openRoom, 1, longAgo);
        startGathering(owner, openRoom);
        // Only one member: never joined by anyone, or everyone else left.
        String aloneRoom = createRoom(owner, "혼자인 방");
        endedGathering(owner, aloneRoom, 1, longAgo);
        String leftRoom = createRoom(owner, "다 나간 방");
        join(friend, leftRoom, owner);
        endedGathering(owner, leftRoom, 1, longAgo);
        post("/v1/rooms/" + leftRoom + "/leave", friend.accessToken(), null);
        // The latest gathering had no photo (an earlier one had).
        String noPhotoRoom = createRoom(owner, "사진 없는 방");
        join(friend, noPhotoRoom, owner);
        endedGathering(owner, noPhotoRoom, 1, longAgo.minus(DAY));
        endedGathering(owner, noPhotoRoom, 0, longAgo);
        // Never met.
        String newRoom = createRoom(owner, "새 방");
        join(friend, newRoom, owner);
        // Deleted.
        String deletedRoom = createRoom(owner, "지운 방");
        join(friend, deletedRoom, owner);
        endedGathering(owner, deletedRoom, 1, longAgo);
        jdbc.sql("UPDATE rooms SET deleted_at = now() WHERE id = :id")
                .param("id", UUID.fromString(deletedRoom))
                .update();
        // The one room that is due, to show the run did nudge.
        String dueRoom = createRoom(owner, "모일 때 된 방");
        join(friend, dueRoom, owner);
        endedGathering(owner, dueRoom, 1, longAgo);

        // At night nothing is sent, not even to the room that is due.
        assertThat(notifier.sendDueReminders(TestClock.todayAt(23, 0))).isZero();
        assertThat(reminderSentAt(dueRoom)).isNull();

        notifier.sendDueReminders(now);

        await().atMost(WAIT).untilAsserted(() -> assertThat(reminders(friendToken)).hasSize(1));
        assertThat(reminders(friendToken).get(0).data()).containsEntry("roomId", dueRoom);
        assertThat(reminderSentAt(dueRoom)).isNotNull();
        for (String roomId : List.of(openRoom, aloneRoom, leftRoom, noPhotoRoom, newRoom, deletedRoom)) {
            assertThat(reminderSentAt(roomId)).as(roomId).isNull();
        }
    }

    // ---- helpers

    private String startNamedGathering(Session member, String roomId, String name) throws Exception {
        Response response = post("/v1/rooms/" + roomId + "/gatherings", member.accessToken(), Map.of("name", name));
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("id").asText();
    }

    /** A closed gathering of the room with this many photos that ended at the given time. */
    private String endedGathering(Session member, String roomId, int photos, Instant endedAt) throws Exception {
        String gatheringId = startGathering(member, roomId);
        if (photos > 0) {
            seedReadyPhotos(gatheringId, member, photos);
        }
        endGathering(member, gatheringId);
        setEndedAt(gatheringId, endedAt);
        return gatheringId;
    }

    /** Moves the gathering in time: it started an hour before the given end. */
    private void setEndedAt(String gatheringId, Instant endedAt) {
        jdbc.sql("UPDATE gatherings SET started_at = :startedAt, ended_at = :endedAt WHERE id = :id")
                .param("startedAt", endedAt.minus(Duration.ofHours(1)).atOffset(ZoneOffset.UTC))
                .param("endedAt", endedAt.atOffset(ZoneOffset.UTC))
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    /** The interval is a test constant. */
    private void setLastActivityAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '10 hours', last_photo_at = now() - interval '"
                        + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private String status(String gatheringId) {
        return jdbc.sql("SELECT status FROM gatherings WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .query(String.class)
                .single();
    }

    private boolean summarySent(String gatheringId) {
        return jdbc.sql("SELECT summary_sent_at IS NOT NULL FROM gatherings WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .query(Boolean.class)
                .single();
    }

    private Instant reminderSentAt(String roomId) {
        return jdbc.sql("SELECT reminder_sent_at FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query((rs, n) -> com.sharecamera.common.Db.instant(rs, "reminder_sent_at"))
                .list()
                .get(0);
    }

    private List<PushMessage> summaries(String pushToken) {
        return ofKind(pushToken, "gathering_summary");
    }

    private List<PushMessage> reminders(String pushToken) {
        return ofKind(pushToken, "gathering_reminder");
    }

    private List<PushMessage> ofKind(String pushToken, String kind) {
        return pushes.to(pushToken).stream()
                .filter(m -> kind.equals(m.data().get("kind")))
                .toList();
    }

    /**
     * Pushes are sent on one thread in order. This sends one more ("gathering started" in a
     * fresh room) and waits for it, so that whatever was queued before has been sent by then.
     */
    private void awaitLaterPush(Session sender, Session receiver, String receiverToken) throws Exception {
        String roomId = createRoom(sender, "표시용 방");
        join(receiver, roomId, sender);
        String marker = startGathering(sender, roomId);
        await().atMost(WAIT).untilAsserted(() -> assertThat(pushes.to(receiverToken))
                .anyMatch(m -> marker.equals(m.data().get("gatheringId"))));
    }
}
