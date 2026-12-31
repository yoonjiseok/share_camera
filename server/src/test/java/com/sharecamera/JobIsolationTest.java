package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.photo.DailyPhotoJobs;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * One item of a job that fails is rolled back alone and retried next run; the others are
 * processed. The failure is a real one: a trigger that refuses to update one row. It is always
 * the item the job takes first.
 */
class JobIsolationTest extends IntegrationTest {

    @Autowired
    DailyPhotoJobs dailyJobs;

    @AfterEach
    void removeTheFailure() {
        heal();
    }

    @Test
    void aLockedPhotoThatCannotBeRemovedDoesNotStopTheOthers() throws Exception {
        Session owner = newUser("방장");
        String gatheringId = startLimitedGathering(owner, createRoom(owner, "우리 방"));
        seedReadyPhotos(gatheringId, owner, 100);
        String broken = uploadPhoto(owner, gatheringId).get("id").asText();
        String other = uploadPhoto(owner, gatheringId).get("id").asText();
        lockExpired(broken, "2 days");
        lockExpired(other, "1 day");
        breakUpdatesOf("photos", UUID.fromString(broken));

        dailyJobs.removeExpiredLockedPhotos(Instant.now());

        assertThat(photoStatus(broken)).isEqualTo("ready");
        assertThat(queuedDeletions(broken)).isZero();
        assertThat(photoStatus(other)).isEqualTo("removed");
        assertOneAlert(1);

        heal();
        dailyJobs.removeExpiredLockedPhotos(Instant.now());
        assertThat(photoStatus(broken)).isEqualTo("removed");
        assertThat(queuedDeletions(broken)).isEqualTo(3);
    }

    @Test
    void aGatheringPastTheFreeRetentionThatFailsDoesNotStopTheOthers() throws Exception {
        Session owner = newUser("방장");
        String brokenGathering = startGathering(owner, createRoom(owner, "첫 방"));
        String broken = uploadPhoto(owner, brokenGathering).get("id").asText();
        endGathering(owner, brokenGathering);
        endedAgo(brokenGathering, "41 days");
        String otherGathering = startGathering(owner, createRoom(owner, "둘째 방"));
        String other = uploadPhoto(owner, otherGathering).get("id").asText();
        endGathering(owner, otherGathering);
        endedAgo(otherGathering, "40 days");
        // Fails after the photos were marked removed: that change has to be rolled back too.
        breakUpdatesOf("gatherings", UUID.fromString(brokenGathering));

        dailyJobs.removePhotosPastFreeRetention(Instant.now());

        assertThat(photoStatus(broken)).isEqualTo("ready");
        assertThat(queuedDeletions(broken)).isZero();
        assertThat(photoStatus(other)).isEqualTo("removed");
        assertOneAlert(1);

        heal();
        dailyJobs.removePhotosPastFreeRetention(Instant.now());
        assertThat(photoStatus(broken)).isEqualTo("removed");
    }

    @Test
    void aPrepaidRoomPastItsRetentionThatFailsDoesNotStopTheOthers() throws Exception {
        Session owner = newUser("방장");
        String brokenRoom = createRoom(owner, "첫 행사");
        prepay(brokenRoom, "small", seoulDay(0));
        String broken = uploadPhoto(owner, openGathering(brokenRoom)).get("id").asText();
        keptUntilAgo(brokenRoom, "2 days");
        String otherRoom = createRoom(owner, "둘째 행사");
        prepay(otherRoom, "small", seoulDay(0));
        String other = uploadPhoto(owner, openGathering(otherRoom)).get("id").asText();
        keptUntilAgo(otherRoom, "1 day");
        breakUpdatesOf("photos", UUID.fromString(broken));

        dailyJobs.removePhotosPastKeepUntil(Instant.now());

        assertThat(photoStatus(broken)).isEqualTo("ready");
        assertThat(queuedDeletions(broken)).isZero();
        assertThat(photoStatus(other)).isEqualTo("removed");
        assertOneAlert(1);

        heal();
        dailyJobs.removePhotosPastKeepUntil(Instant.now());
        assertThat(photoStatus(broken)).isEqualTo("removed");
    }

    @Test
    void aSubscriptionThatCannotExpireDoesNotStopTheOthers() throws Exception {
        Session owner = newUser("방장");
        // Room ids are time ordered and the job goes by room id: the first one fails.
        String brokenRoom = createRoom(owner, "첫 방");
        String otherRoom = createRoom(owner, "둘째 방");
        subscribe(brokenRoom);
        subscribe(otherRoom);
        Instant later = Instant.now().plus(Duration.ofDays(400));
        // Fails after the subscription was marked expired: that has to be rolled back too.
        breakUpdatesOf("rooms", UUID.fromString(brokenRoom));

        planService.expireEndedSubscriptions(later);

        assertThat(roomPlan(brokenRoom)).isEqualTo("subscription");
        assertThat(subscriptionStatus(brokenRoom)).isEqualTo("active");
        assertThat(roomPlan(otherRoom)).isEqualTo("free");
        assertThat(subscriptionStatus(otherRoom)).isEqualTo("expired");
        assertOneAlert(1);

        heal();
        planService.expireEndedSubscriptions(later);
        assertThat(roomPlan(brokenRoom)).isEqualTo("free");
    }

    private void assertOneAlert(int failures) {
        assertThat(operatorNotices.alerts).hasSize(1);
        assertThat(operatorNotices.alerts.get(0).message())
                .contains(failures + "건")
                // No ids in an alert.
                .doesNotContainPattern("[0-9a-f]{8}-[0-9a-f]{4}-");
    }

    private void breakUpdatesOf(String table, UUID id) {
        jdbc.sql("CREATE OR REPLACE FUNCTION test_refuse() RETURNS trigger LANGUAGE plpgsql AS "
                        + "'BEGIN RAISE EXCEPTION ''refused by test''; END'")
                .update();
        jdbc.sql("CREATE TRIGGER test_refuse_one BEFORE UPDATE ON " + table + " FOR EACH ROW WHEN (OLD.id = '" + id
                        + "') EXECUTE FUNCTION test_refuse()")
                .update();
    }

    private void heal() {
        for (String table : new String[] {"photos", "gatherings", "rooms"}) {
            jdbc.sql("DROP TRIGGER IF EXISTS test_refuse_one ON " + table).update();
        }
    }

    private String openGathering(String roomId) {
        return jdbc.sql("SELECT id::text FROM gatherings WHERE room_id = :id AND status = 'open'")
                .param("id", UUID.fromString(roomId))
                .query(String.class)
                .single();
    }

    private void lockExpired(String photoId, String ago) {
        jdbc.sql("UPDATE photos SET lock_expires_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(photoId))
                .update();
    }

    private void endedAgo(String gatheringId, String ago) {
        jdbc.sql("UPDATE gatherings SET started_at = now() - interval '60 days', ended_at = now() - interval '"
                        + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    private void keptUntilAgo(String roomId, String ago) {
        jdbc.sql("UPDATE rooms SET keep_until = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }
}
