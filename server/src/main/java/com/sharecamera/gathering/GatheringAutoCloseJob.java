package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every few minutes, closes gatherings that have been inactive for the configured duration. */
@Component
public class GatheringAutoCloseJob {

    private static final Logger log = LoggerFactory.getLogger(GatheringAutoCloseJob.class);

    private final GatheringService gatheringService;

    public GatheringAutoCloseJob(GatheringService gatheringService) {
        this.gatheringService = gatheringService;
    }

    @Scheduled(
            initialDelayString = "${app.gathering.auto-close-check-interval}",
            fixedDelayString = "${app.gathering.auto-close-check-interval}")
    public void run() {
        int closed = gatheringService.closeInactive(Db.now());
        if (closed > 0) {
            log.info("Auto-closed {} inactive gathering(s)", closed);
        }
    }
}
