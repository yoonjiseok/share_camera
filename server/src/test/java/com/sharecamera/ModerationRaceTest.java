package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.moderation.ModerationService;
import com.sharecamera.photo.DailyPhotoJobs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * Kicks and bulk removals against what runs at the same time. Calling the service inside the
 * transaction of {@code whileLocked} makes it commit together with the held lock.
 */
@TestPropertySource(properties = "app.moderation.removal-batch-size=2")
class ModerationRaceTest extends HardeningSupport {

    private static final String LOCK_ROOM = "SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE";

    @Autowired
    ModerationService moderation;

    @Autowired
    DailyPhotoJobs jobs;

    private record Room(Session creator, String id, Session guest, String gatheringId) {}

    private Room room() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "행사");
        Session guest = newGuest("하객", roomId, creator);
        return new Room(creator, roomId, guest, startGathering(creator, roomId));
    }

    private void kick(Room room) {
        moderation.kick(uuid(room.creator().userId()), uuid(room.id()), uuid(room.guest().userId()), true);
    }

    private Response complete(Room room, String photoId) throws Exception {
        return post("/v1/photos/" + photoId + "/complete", room.guest().accessToken(), null);
    }

    private int readyPhotosOf(Session who) {
        return jdbc.sql("SELECT count(*) FROM photos WHERE uploader_id = :id AND status = 'ready'")
                .param("id", uuid(who.userId()))
                .query(Integer.class)
                .single();
    }

    /** Every file of a removed photo is queued for deletion exactly once. */
    private void assertQueuedOnce(List<String> photoIds) {
        for (String photoId : photoIds) {
            assertThat(photoStatus(photoId)).isEqualTo("removed");
            assertThat(queuedDeletions(photoId)).isEqualTo(3);
        }
    }

    @Test
    void aKickThatWinsAgainstACompletionRefusesIt() throws Exception {
        Room room = room();
        String photoId = uploadFilesOnly(room.guest(), room.gatheringId());

        Response completed =
                whileLocked(LOCK_ROOM, uuid(room.id()), () -> complete(room, photoId), () -> kick(room));

        assertError(completed, 403, "FORBIDDEN");
        assertQueuedOnce(List.of(photoId));
        assertThat(readyPhotosOf(room.guest())).isZero();
    }

    @Test
    void aCompletionThatWinsAgainstAKickIsRemovedByIt() throws Exception {
        Room room = room();
        String photoId = uploadFilesOnly(room.guest(), room.gatheringId());
        CompletableFuture<Void> kicked = new CompletableFuture<>();

        // The completion holds the room and waits for the gathering; the kick waits for the room.
        Response completed = whileLocked(
                "SELECT id FROM gatherings WHERE id = :id FOR UPDATE",
                uuid(room.gatheringId()),
                () -> complete(room, photoId),
                () -> {
                    new Thread(() -> {
                                try {
                                    kick(room);
                                    kicked.complete(null);
                                } catch (Throwable e) {
                                    kicked.completeExceptionally(e);
                                }
                            })
                            .start();
                    sleep(500);
                    assertThat(kicked).isNotDone();
                });
        kicked.get(30, TimeUnit.SECONDS);

        assertThat(completed.status()).isEqualTo(200);
        assertThat(photoStatus(photoId)).isEqualTo("removed");
        assertThat(readyPhotosOf(room.guest())).isZero();
    }

    @Test
    void manyCompletionsDuringAKickLeaveNoPhotoBehind() throws Exception {
        for (int round = 0; round < 3; round++) {
            Room room = room();
            List<String> photoIds = new ArrayList<>();
            List<Callable<Object>> calls = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String photoId = uploadFilesOnly(room.guest(), room.gatheringId());
                photoIds.add(photoId);
                calls.add(() -> complete(room, photoId).status());
            }
            calls.add(() -> {
                kick(room);
                return 0;
            });

            List<Object> results = together(calls);

            assertThat(results.subList(0, 6)).allMatch(status -> List.of(200, 403, 404).contains(status));
            assertThat(readyPhotosOf(room.guest())).isZero();
            for (String photoId : photoIds) {
                assertThat(photoStatus(photoId)).isEqualTo("removed");
            }
        }
    }

    @Test
    void aKickThatWinsAgainstARejoinRefusesIt() throws Exception {
        Room room = room();
        String code = createInvite(room.creator(), room.id());
        post("/v1/rooms/" + room.id() + "/leave", room.guest().accessToken(), null);

        Response accepted = whileLocked(
                LOCK_ROOM,
                uuid(room.id()),
                () -> post("/v1/invites/" + code + "/accept", room.guest().accessToken(), null),
                () -> kick(room));

        assertError(accepted, 403, "KICKED_FROM_ROOM");
    }

    @Test
    void rejoiningAndBeingKickedAtOnceEndsKicked() throws Exception {
        for (int round = 0; round < 5; round++) {
            Room room = room();
            String code = createInvite(room.creator(), room.id());
            post("/v1/rooms/" + room.id() + "/leave", room.guest().accessToken(), null);

            together(List.of(
                    () -> post("/v1/invites/" + code + "/accept", room.guest().accessToken(), null),
                    () -> {
                        kick(room);
                        return null;
                    }));

            assertError(get("/v1/rooms/" + room.id(), room.guest().accessToken()), 403, "FORBIDDEN");
        }
    }

    @Test
    void anUploadStartedDuringAKickIsRefused() throws Exception {
        Room room = room();

        Response started = whileLocked(
                "SELECT user_id FROM room_members WHERE user_id = :id FOR UPDATE",
                uuid(room.guest().userId()),
                () -> startUpload(room.guest(), room.gatheringId(), newHash(), "camera"),
                () -> kick(room));

        assertError(started, 403, "FORBIDDEN");
        assertThat(jdbc.sql("SELECT count(*) FROM photos WHERE uploader_id = :id")
                        .param("id", uuid(room.guest().userId()))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void aKickedParticipantCannotReplaceTheLinkWithACallAlreadyOnItsWay() throws Exception {
        Room room = room();

        Response created = whileLocked(
                LOCK_ROOM,
                uuid(room.id()),
                () -> post("/v1/rooms/" + room.id() + "/invites", room.guest().accessToken(), null),
                () -> kick(room));

        assertError(created, 403, "FORBIDDEN");
    }

    @Test
    void theUploaderAndTheCreatorRemovingAtOnceQueueEveryFileOnce() throws Exception {
        Room room = room();
        List<String> photoIds = new ArrayList<>();
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String photoId = uploadPhoto(room.guest(), room.gatheringId()).get("id").asText();
            photoIds.add(photoId);
            calls.add(() -> delete("/v1/photos/" + photoId, room.guest().accessToken(), null)
                    .status());
        }
        calls.add(() -> post(
                        "/v1/rooms/" + room.id() + "/members/" + room.guest().userId() + "/photos/remove",
                        room.creator().accessToken(),
                        null)
                .status());

        List<Object> results = together(calls);

        // The uploader is answered "gone" when the creator was faster.
        assertThat(results.subList(0, 5)).allMatch(status -> List.of(204, 404).contains(status));
        assertThat(results.get(5)).isEqualTo(200);
        assertQueuedOnce(photoIds);
        assertThat(jdbc.sql("SELECT photo_count FROM gatherings WHERE id = :id")
                        .param("id", uuid(room.gatheringId()))
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void twoCreatorTabsShareTheWork() throws Exception {
        Room room = room();
        List<String> photoIds = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            photoIds.add(uploadPhoto(room.guest(), room.gatheringId()).get("id").asText());
        }
        Callable<Object> all = () -> moderation.removeAllOf(
                uuid(room.creator().userId()), uuid(room.id()), uuid(room.guest().userId()));
        Callable<Object> some = () -> moderation.removePhotos(
                uuid(room.creator().userId()),
                uuid(room.id()),
                photoIds.reversed().stream().map(UUID::fromString).toList());

        List<Object> removed = together(List.of(all, some));

        assertThat((int) removed.get(0) + (int) removed.get(1)).isEqualTo(7);
        assertQueuedOnce(photoIds);
    }

    @Test
    void bulkRemovalAlongsideTheDailyJobQueuesEveryFileOnce() throws Exception {
        Session creator = newUser("방장");
        String roomId = createRoom(creator, "우리 방");
        Session guest = newGuest("하객", roomId, creator);
        String gatheringId = startLimitedGathering(creator, roomId);
        seedReadyPhotos(gatheringId, creator, 100);
        List<String> locked = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            locked.add(uploadPhoto(guest, gatheringId).get("id").asText());
        }
        jdbc.sql("UPDATE photos SET lock_expires_at = now() - interval '1 hour' WHERE locked AND gathering_id = :id")
                .param("id", uuid(gatheringId))
                .update();

        together(List.of(
                () -> moderation.removeAllOf(uuid(creator.userId()), uuid(roomId), uuid(guest.userId())),
                () -> jobs.removeExpiredLockedPhotos(Instant.now())));

        assertQueuedOnce(locked);
    }

    private static List<Object> together(List<? extends Callable<?>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CyclicBarrier start = new CyclicBarrier(calls.size());
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<?> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
