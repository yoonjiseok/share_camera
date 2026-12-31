package com.sharecamera.photo;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.report.OperatorAlerts;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The daily jobs of CLAUDE.md "정기 작업" that touch photos, and the purge of old bookkeeping rows. Each step runs on its own so a
 * failure in one does not skip the others, and each photo / gathering is removed in its own
 * transaction. Nobody is notified: the web page shows banners instead.
 */
@Component
public class DailyPhotoJobs {

    private static final Logger log = LoggerFactory.getLogger(DailyPhotoJobs.class);

    private final PhotoRemover remover;

    private final JdbcClient jdbc;
    private final Duration historyRetention;

    private final OperatorAlerts alerts;

    public DailyPhotoJobs(PhotoRemover remover, JdbcClient jdbc, AppProperties properties, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.remover = remover;
        this.jdbc = jdbc;
        this.historyRetention = properties.jobs().historyRetention();
    }

    @Scheduled(cron = "${app.jobs.daily-cron}", zone = "${app.jobs.daily-zone}")
    public void run() {
        alerts.runJob("daily", this::runSteps);
    }

    private void runSteps() {
        Instant now = Db.now();
        step("locked photo expiry", () -> removeExpiredLockedPhotos(now));
        step("free retention", () -> removePhotosPastFreeRetention(now));
        step("prepaid retention", () -> removePhotosPastKeepUntil(now));
        step("pending cleanup", () -> remover.deleteStalePending(now));
        step("history purge", () -> purgeHistory(now));
    }

    /**
     * Deletes refresh tokens long dead and file deletions long done; no files are touched.
     * A dead refresh token stays while the session still needs it: the exchanged one whose
     * successor was never used (a lost answer can come back any time), and a superseded one
     * of a session still going on (presenting it must end that session).
     */
    public int purgeHistory(Instant now) {
        Instant cutoff = now.minus(historyRetention);
        return jdbc.sql("""
                                DELETE FROM refresh_tokens t
                                 WHERE t.expires_at <= :cutoff
                                    OR (t.revoked_at <= :cutoff
                                        AND NOT EXISTS (
                                            SELECT 1 FROM refresh_tokens s
                                             WHERE s.id = t.replaced_by
                                               AND s.revoked_at IS NULL AND s.expires_at > :now)
                                        AND NOT (t.superseded AND EXISTS (
                                            SELECT 1 FROM refresh_tokens live
                                             WHERE live.session_id = t.session_id
                                               AND live.revoked_at IS NULL AND live.expires_at > :now)))
                                """)
                        .param("cutoff", Db.ts(cutoff))
                        .param("now", Db.ts(now))
                        .update()
                + jdbc.sql("DELETE FROM storage_deletions WHERE done_at <= :cutoff")
                        .param("cutoff", Db.ts(cutoff))
                        .update();
    }

    /** Removes locked photos whose lock_expires_at has passed. */
    public int removeExpiredLockedPhotos(Instant now) {
        return each("locked photo expiry", "photo", remover.findExpiredLocked(now),
                photoId -> remover.removeExpiredLocked(photoId, now) ? 1 : 0);
    }

    /** Free rooms: removes the photos of gatherings that ended longer ago than the free retention. */
    public int removePhotosPastFreeRetention(Instant now) {
        return each("free retention", "gathering", remover.findGatheringsPastFreeRetention(now),
                gatheringId -> remover.removeGatheringPastFreeRetention(gatheringId, now));
    }

    /** Prepaid rooms: removes every photo of a room whose retention ended. */
    public int removePhotosPastKeepUntil(Instant now) {
        return each("prepaid retention", "room", remover.findRoomsPastKeepUntil(now),
                roomId -> remover.removeRoomPastKeepUntil(roomId, now));
    }

    /**
     * Each item in its own transaction (the remover's) and its own try: one that fails is rolled
     * back alone, found again next run, and the others still go.
     */
    private int each(String step, String item, List<UUID> ids, ToIntFunction<UUID> removal) {
        int removed = 0;
        int failed = 0;
        for (UUID id : ids) {
            try {
                removed += removal.applyAsInt(id);
            } catch (RuntimeException e) {
                failed++;
                log.error("Daily job '{}': {} {} failed", step, item, id, e);
            }
        }
        if (failed > 0) {
            alerts.raise("job-items:" + step, "일일 작업에서 " + failed + "건을 처리하지 못했어요. 서버 로그를 확인해 주세요.");
        }
        return removed;
    }

    private interface Step {
        int run();
    }

    private void step(String name, Step step) {
        try {
            int affected = step.run();
            if (affected > 0) {
                log.info("Daily job '{}': {}", name, affected);
            }
        } catch (RuntimeException e) {
            log.error("Daily job '{}' failed", name, e);
            alerts.raise("job:" + name, "예약 작업이 실패했어요: " + e.getClass().getSimpleName());
        }
    }
}
