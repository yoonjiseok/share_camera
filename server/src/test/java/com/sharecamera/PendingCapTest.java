package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Unfinished uploads are capped, so that they cannot be used as free storage. */
@TestPropertySource(properties = {"app.limit.max-pending-per-uploader=3", "app.limit.max-pending-per-room=5"})
class PendingCapTest extends IntegrationTest {

    @Test
    void unfinishedUploadsAreCappedPerParticipantAndPerRoom() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "우리 방");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);
        String first = newHash();
        assertThat(startUpload(owner, gatheringId, first, "camera").status()).isEqualTo(200);
        assertThat(startUpload(owner, gatheringId, newHash(), "camera").status()).isEqualTo(200);
        assertThat(startUpload(owner, gatheringId, newHash(), "camera").status()).isEqualTo(200);

        assertError(startUpload(owner, gatheringId, newHash(), "camera"), 429, "RATE_LIMITED");
        // Resuming one of them is not a new row.
        assertThat(startUpload(owner, gatheringId, first, "camera").status()).isEqualTo(200);

        assertThat(startUpload(friend, gatheringId, newHash(), "camera").status()).isEqualTo(200);
        assertThat(startUpload(friend, gatheringId, newHash(), "camera").status()).isEqualTo(200);
        assertError(startUpload(friend, gatheringId, newHash(), "camera"), 429, "RATE_LIMITED");
    }

    @Test
    void leavingAndRejoiningDoesNotExhaustTheRoom() throws Exception {
        Room room = room();
        for (int round = 0; round < 3; round++) {
            Session guest = newGuest("손님" + round, room.roomId(), room.owner());
            for (int i = 0; i < 3; i++) {
                assertThat(startUpload(guest, room.gatheringId(), newHash(), "camera").status())
                        .isEqualTo(200);
            }
            leave(guest, room.roomId());
        }
        assertThat(startUpload(room.owner(), room.gatheringId(), newHash(), "camera").status())
                .isEqualTo(200);
    }

    @Test
    void leavingTakesOutOnlyTheLeaversUnfinishedUploadsInThatRoom() throws Exception {
        Room room = room();
        Room elsewhere = room();
        Session leaver = newUser("나감");
        join(leaver, room.roomId(), room.owner());
        join(leaver, elsewhere.roomId(), elsewhere.owner());

        String ready = uploadPhoto(leaver, room.gatheringId()).get("id").asText();
        String hash = newHash();
        Response started = startUpload(leaver, room.gatheringId(), hash, "camera");
        putFiles(started.body().get("uploads"));
        String unfinished = started.body().get("photo").get("id").asText();
        String othersPending = uploadFilesOnly(room.owner(), room.gatheringId());
        String inOtherRoom = uploadFilesOnly(leaver, elsewhere.gatheringId());

        leave(leaver, room.roomId());

        assertThat(photoStatus(unfinished)).isEqualTo("removed");
        assertThat(queuedDeletions(unfinished)).isEqualTo(3);
        assertThat(photoStatus(ready)).isEqualTo("ready");
        assertThat(queuedDeletions(ready)).isZero();
        assertThat(photoStatus(othersPending)).isEqualTo("pending");
        assertThat(photoStatus(inOtherRoom)).isEqualTo("pending");

        join(leaver, room.roomId(), room.owner());
        assertError(post("/v1/photos/" + unfinished + "/complete", leaver.accessToken(), null), 410, "PHOTO_REMOVED");
        // The same file can be started again.
        assertThat(startUpload(leaver, room.gatheringId(), hash, "camera")
                        .body()
                        .get("photo")
                        .get("id")
                        .asText())
                .isNotEqualTo(unfinished);
    }

    /** Rows left behind by someone who left before leaving took them out. */
    @Test
    void unfinishedUploadsOfSomeoneNoLongerInTheRoomDoNotCountForTheRoom() throws Exception {
        Room room = room();
        Session gone = newGuest("간사람", room.roomId(), room.owner());
        Session friend = newGuest("친구", room.roomId(), room.owner());
        fill(gone, room, 3);
        fill(friend, room, 2);
        assertError(startUpload(room.owner(), room.gatheringId(), newHash(), "camera"), 429, "RATE_LIMITED");

        jdbc.sql("UPDATE room_members SET left_at = now() WHERE user_id = :id")
                .param("id", UUID.fromString(gone.userId()))
                .update();
        assertThat(startUpload(room.owner(), room.gatheringId(), newHash(), "camera").status())
                .isEqualTo(200);
    }

    @Test
    void unfinishedUploadsStopCountingForTheRoomAfterAWhileButNotForTheirUploader() throws Exception {
        Room room = room();
        Session first = newGuest("하나", room.roomId(), room.owner());
        Session second = newGuest("둘", room.roomId(), room.owner());
        fill(first, room, 3);
        fill(second, room, 2);

        age(room.roomId(), "110 minutes");
        assertError(startUpload(room.owner(), room.gatheringId(), newHash(), "camera"), 429, "RATE_LIMITED");

        age(room.roomId(), "20 minutes");
        assertThat(startUpload(room.owner(), room.gatheringId(), newHash(), "camera").status())
                .isEqualTo(200);
        assertError(startUpload(first, room.gatheringId(), newHash(), "camera"), 429, "RATE_LIMITED");
    }

    @Test
    void withdrawalLeavesNoUnfinishedUploadBehind() throws Exception {
        Room room = room();
        Session friend = newUser("친구");
        join(friend, room.roomId(), room.owner());
        String unfinished = uploadFilesOnly(friend, room.gatheringId());

        assertThat(delete("/v1/me", friend.accessToken(), null).status()).isEqualTo(204);

        assertThat(photoStatus(unfinished)).isEqualTo("removed");
    }

    private record Room(Session owner, String roomId, String gatheringId) {}

    private Room room() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        return new Room(owner, roomId, startGathering(owner, roomId));
    }

    private void leave(Session member, String roomId) throws Exception {
        assertThat(post("/v1/rooms/" + roomId + "/leave", member.accessToken(), null).status())
                .isEqualTo(204);
    }

    private void fill(Session uploader, Room room, int count) throws Exception {
        for (int i = 0; i < count; i++) {
            assertThat(startUpload(uploader, room.gatheringId(), newHash(), "camera").status())
                    .isEqualTo(200);
        }
    }

    private void age(String roomId, String interval) {
        jdbc.sql("UPDATE photos SET created_at = created_at - interval '" + interval + "' WHERE room_id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }
}
