package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import com.sharecamera.report.OperatorAlerts;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every few minutes, closes gatherings that have been inactive for the configured duration and
 * the event gatherings of prepaid rooms whose upload period is over.
 */
@Component
public class GatheringAutoCloseJob {

    private static final Logger log = LoggerFactory.getLogger(GatheringAutoCloseJob.class);

    private final GatheringService gatheringService;

    private final OperatorAlerts alerts;

    public GatheringAutoCloseJob(GatheringService gatheringService, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.gatheringService = gatheringService;
    }

    @Scheduled(
            initialDelayString = "${app.gathering.auto-close-check-interval}",
            fixedDelayString = "${app.gathering.auto-close-check-interval}")
    public void run() {
        alerts.runJob("gathering auto-close", this::close);
    }

    private void close() {
        Instant now = Db.now();
        int closed = gatheringService.closeInactive(now) + gatheringService.closeFinishedEvents(now);
        if (closed > 0) {
            log.info("Auto-closed {} gathering(s)", closed);
        }
    }
}
