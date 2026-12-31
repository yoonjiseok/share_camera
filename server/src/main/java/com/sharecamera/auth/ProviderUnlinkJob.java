package com.sharecamera.auth;

import com.sharecamera.common.Db;
import com.sharecamera.report.OperatorAlerts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Retries Kakao unlinks that failed at withdrawal. */
@Component
public class ProviderUnlinkJob {

    private static final Logger log = LoggerFactory.getLogger(ProviderUnlinkJob.class);

    private final ProviderUnlinkService unlinkService;

    private final OperatorAlerts alerts;

    public ProviderUnlinkJob(ProviderUnlinkService unlinkService, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.unlinkService = unlinkService;
    }

    @Scheduled(
            initialDelayString = "${app.auth.unlink.retry-interval}",
            fixedDelayString = "${app.auth.unlink.retry-interval}")
    public void run() {
        alerts.runJob("provider unlink", this::retry);
    }

    private void retry() {
        int done = unlinkService.retryDue(Db.now());
        if (done > 0) {
            log.info("{} provider unlink(s) completed on retry", done);
        }
    }
}
