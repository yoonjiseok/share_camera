package com.sharecamera.photo;

import com.sharecamera.common.Db;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The daily jobs of CLAUDE.md "정기 작업" that touch photos. Each step runs on its own so a
 * failure in one does not skip the others, and each photo / gathering is removed in its own
 * transaction. Nobody is notified: the web page shows banners instead.
 */
@Component
public class DailyPhotoJobs {

    private static final Logger log = LoggerFactory.getLogger(DailyPhotoJobs.class);

    private final PhotoRemover remover;

    public DailyPhotoJobs(PhotoRemover remover) {
        this.remover = remover;
    }

    @Scheduled(cron = "${app.jobs.daily-cron}", zone = "${app.jobs.daily-zone}")
    public void run() {
        Instant now = Db.now();
        step("locked photo expiry", () -> removeExpiredLockedPhotos(now));
        step("free retention", () -> removePhotosPastFreeRetention(now));
        step("prepaid retention", () -> removePhotosPastKeepUntil(now));
        step("pending cleanup", () -> remover.deleteStalePending(now));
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

    /** Prepaid rooms: removes every photo of a room whose retention ended. */
    public int removePhotosPastKeepUntil(Instant now) {
        int removed = 0;
        for (UUID roomId : remover.findRoomsPastKeepUntil(now)) {
            removed += remover.removeRoomPastKeepUntil(roomId, now);
        }
        return removed;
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
