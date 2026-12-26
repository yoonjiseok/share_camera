package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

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
}
