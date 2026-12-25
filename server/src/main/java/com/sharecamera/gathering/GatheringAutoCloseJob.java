package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every few minutes, closes gatherings that have been inactive for the configured duration
 * and sends the gathering summaries that are due: of the gatherings just closed, and of
 * those that ended during the quiet hours once the window is over.
 */
@Component
public class GatheringAutoCloseJob {

    private static final Logger log = LoggerFactory.getLogger(GatheringAutoCloseJob.class);

    private final GatheringService gatheringService;
    private final GatheringNotifier gatheringNotifier;

    public GatheringAutoCloseJob(GatheringService gatheringService, GatheringNotifier gatheringNotifier) {
        this.gatheringService = gatheringService;
        this.gatheringNotifier = gatheringNotifier;
    }

    @Scheduled(
            initialDelayString = "${app.gathering.auto-close-check-interval}",
            fixedDelayString = "${app.gathering.auto-close-check-interval}")
    public void run() {
        int closed = gatheringService.closeInactive(Db.now());
        if (closed > 0) {
            log.info("Auto-closed {} inactive gathering(s)", closed);
        }
        gatheringNotifier.sendDueSummaries();
    }
}
