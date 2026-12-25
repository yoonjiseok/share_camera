package com.sharecamera.photo;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.push.PushNotifier;
import com.sharecamera.subscription.RoomCoverage;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The daily jobs of CLAUDE.md "정기 작업" that touch photos. Each step runs on its own so a
 * failure in one does not skip the others, and each photo / gathering is removed in its own
 * transaction.
 *
 * Two runs a day: the clean-up at night, which sends no pushes, and the deletion notices at
 * the daytime push slot, so nobody is woken by them.
 */
@Component
public class DailyPhotoJobs {

    private static final Logger log = LoggerFactory.getLogger(DailyPhotoJobs.class);
    /** The notices run once a day, so each photo falls into exactly one day-wide notice window. */
    private static final Duration RUN_INTERVAL = Duration.ofDays(1);

    private record Expiring(UUID roomId, int photoCount) {}

    private final JdbcClient jdbc;
    private final PhotoRemover remover;
    private final PushNotifier pushNotifier;
    private final RoomCoverage coverage;
    private final Duration grace;
    private final Duration deletionNotice;

    public DailyPhotoJobs(
            JdbcClient jdbc,
            PhotoRemover remover,
            PushNotifier pushNotifier,
            RoomCoverage coverage,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.remover = remover;
        this.pushNotifier = pushNotifier;
        this.coverage = coverage;
        this.grace = properties.subscription().grace();
        this.deletionNotice = properties.limit().deletionNotice();
    }

    @Scheduled(cron = "${app.jobs.daily-cron}", zone = "${app.jobs.daily-zone}")
    public void run() {
        Instant now = Db.now();
        step("locked photo expiry", () -> removeExpiredLockedPhotos(now));
        step("free retention", () -> removePhotosPastFreeRetention(now));
        step("pending cleanup", () -> remover.deleteStalePending(now));
    }

    @Scheduled(cron = "${app.jobs.daytime-push-cron}", zone = "${app.jobs.daily-zone}")
    public void runDaytimeNotices() {
        Instant now = Db.now();
        step("deletion notice", () -> notifyLockedPhotosExpiring(now));
        step("grace ending notice", () -> notifyGraceEnding(now));
    }

    /** Removes locked photos whose lock_expires_at has passed. */
    public int removeExpiredLockedPhotos(Instant now) {
        int removed = 0;
        for (UUID photoId : remover.findExpiredLocked(now)) {
            if (remover.removeExpiredLocked(photoId, now)) {
                removed++;
            }
        }
        return removed;
    }

    /** Free rooms: removes the photos of gatherings that ended longer ago than the free retention. */
    public int removePhotosPastFreeRetention(Instant now) {
        int removed = 0;
        for (UUID gatheringId : remover.findGatheringsPastFreeRetention(now)) {
            removed += remover.removeGatheringPastFreeRetention(gatheringId, now);
        }
        return removed;
    }

    /**
     * Tells each room about its locked photos that will be removed in the configured notice
     * period (3 days).
     *
     * @return number of rooms notified
     */
    public int notifyLockedPhotosExpiring(Instant now) {
        Instant until = now.plus(deletionNotice);
        List<Expiring> expiring = jdbc.sql("""
                        SELECT room_id, count(*) AS photo_count FROM photos
                         WHERE locked AND status = 'ready'
                           AND lock_expires_at > :from AND lock_expires_at <= :until
                         GROUP BY room_id
                        """)
                .param("from", Db.ts(until.minus(RUN_INTERVAL)))
                .param("until", Db.ts(until))
                .query((rs, n) -> new Expiring(Db.uuid(rs, "room_id"), rs.getInt("photo_count")))
                .list();
        for (Expiring room : expiring) {
            pushNotifier.lockedPhotosExpiring(room.roomId(), room.photoCount(), deletionNotice);
        }
        return expiring.size();
    }

    /**
     * Tells each room that stopped being a subscribed room, and whose grace period (30 days)
     * ends within the notice period (3 days), that the free retention is about to apply to
     * its old gatherings. Once per coverage end; nothing is removed here.
     *
     * @return number of rooms notified
     */
    public int notifyGraceEnding(Instant now) {
        List<UUID> rooms = coverage.claimGraceEndingNotices(now, grace, deletionNotice);
        for (UUID roomId : rooms) {
            pushNotifier.graceExpiring(roomId, deletionNotice);
        }
        return rooms.size();
    }

    private interface Step {
        int run();
    }

    private static void step(String name, Step step) {
        try {
            int affected = step.run();
            if (affected > 0) {
                log.info("Daily job '{}': {}", name, affected);
            }
        } catch (RuntimeException e) {
            log.error("Daily job '{}' failed", name, e);
        }
    }
}
