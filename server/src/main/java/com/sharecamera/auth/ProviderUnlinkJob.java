package com.sharecamera.auth;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Retries provider unlinks (Kakao unlink, Apple token revocation) that failed at withdrawal. */
@Component
public class ProviderUnlinkJob {

    private static final Logger log = LoggerFactory.getLogger(ProviderUnlinkJob.class);

    private final ProviderUnlinkService unlinkService;

    public ProviderUnlinkJob(ProviderUnlinkService unlinkService) {
        this.unlinkService = unlinkService;
    }

    @Scheduled(
            initialDelayString = "${app.auth.unlink.retry-interval}",
            fixedDelayString = "${app.auth.unlink.retry-interval}")
    public void run() {
        int done = unlinkService.retryDue(Db.now());
        if (done > 0) {
            log.info("{} provider unlink(s) completed on retry", done);
        }
    }
}
