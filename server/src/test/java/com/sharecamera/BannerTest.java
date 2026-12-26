package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the "안내 배너" need: close to the limit, locked photos, photos about to be deleted. */
class BannerTest extends IntegrationTest {

    @Test
    void theGatheringSaysWhenToWarnAboutTheLimit() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String first = startGathering(owner, roomId);
        assertThat(get("/v1/gatherings/" + first, owner.accessToken()).body().get("limitWarningAt").asInt())
                .isEqualTo(80);
        exemptFromLimit(first);
        assertThat(get("/v1/gatherings/" + first, owner.accessToken()).body().get("limitWarningAt").isNull())
                .isTrue();
        endGathering(owner, first);
        aDayPasses(roomId);
        String second = startGathering(owner, roomId);

        assertThat(get("/v1/gatherings/" + second, owner.accessToken()).body().get("limitWarningAt").asInt())
                .isEqualTo(80);
    }

    @Test
    void theRoomTellsAboutLockedPhotosAndWhenPhotosWillBeDeleted() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        JsonNode empty = room(owner, roomId);
        assertThat(empty.get("lockedPhotos").isNull()).isTrue();
        assertThat(empty.get("photoDeletion").isNull()).isTrue();
        assertThat(empty.get("deletionNoticeDays").asInt()).isEqualTo(3);

        String gatheringId = startLimitedGathering(owner, roomId);
        seedReadyPhotos(gatheringId, owner, 100);
        JsonNode locked = uploadPhoto(owner, gatheringId);
        endGathering(owner, gatheringId);

        JsonNode room = room(owner, roomId);
        assertThat(room.get("lockedPhotos").get("count").asInt()).isEqualTo(1);
        assertThat(Instant.parse(room.get("lockedPhotos").get("expiresAt").asText()))
                .isEqualTo(Instant.parse(locked.get("lockExpiresAt").asText()));
        // Free room: 30 days after the gathering ended.
        Instant endedAt = Instant.parse(get("/v1/gatherings/" + gatheringId, owner.accessToken())
                .body().get("endedAt").asText());
        assertThat(Instant.parse(room.get("photoDeletion").get("at").asText()))
                .isEqualTo(endedAt.plus(Duration.ofDays(30)));
        assertThat(room.get("photoDeletion").get("photoCount").asInt()).isEqualTo(101);
    }

    @Test
    void aSubscribedRoomDeletesNothingAndAfterItsCoverageEndedTheGraceCounts() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String gatheringId = startGathering(owner, roomId);
        uploadPhoto(owner, gatheringId);
        endGathering(owner, gatheringId);
        jdbc.sql("UPDATE gatherings SET ended_at = now() - interval '100 days' WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
        subscribe(roomId);
        assertThat(room(owner, roomId).get("photoDeletion").isNull()).isTrue();

        expireSubscription(roomId);
        setCoverageEndedAgo(roomId, "28 days");

        JsonNode deletion = room(owner, roomId).get("photoDeletion");
        assertThat(Instant.parse(deletion.get("at").asText()))
                .isEqualTo(coverageEndedAt(roomId).plus(Duration.ofDays(30)));
        assertThat(deletion.get("photoCount").asInt()).isEqualTo(1);
    }

    @Test
    void aPrepaidRoomShowsItsDeletionFromFourteenDaysBeforeKeepUntil() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "결혼식");
        prepay(roomId, "small", seoulDay(0));
        JsonNode empty = room(owner, roomId);
        assertThat(empty.get("photoDeletion").isNull()).isTrue();
        assertThat(empty.get("deletionNoticeDays").asInt()).isEqualTo(14);

        uploadPhoto(owner, eventGathering(roomId));

        JsonNode room = room(owner, roomId);
        assertThat(room.get("photoDeletion").get("at").asText())
                .isEqualTo(room.get("prepaid").get("keepUntil").asText());
        assertThat(room.get("photoDeletion").get("photoCount").asInt()).isEqualTo(1);
        assertThat(room.get("lockedPhotos").isNull()).isTrue();
    }

    private JsonNode room(Session user, String roomId) throws Exception {
        return get("/v1/rooms/" + roomId, user.accessToken()).body();
    }
}
