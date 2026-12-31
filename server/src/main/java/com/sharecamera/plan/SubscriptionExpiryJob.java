package com.sharecamera.plan;

import com.sharecamera.common.Db;
import com.sharecamera.report.OperatorAlerts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Hourly: subscriptions whose paid period is over become expired. */
@Component
public class SubscriptionExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionExpiryJob.class);

    private final RoomPlanService planService;

    private final OperatorAlerts alerts;

    public SubscriptionExpiryJob(RoomPlanService planService, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.planService = planService;
    }

    @Scheduled(
            initialDelayString = "${app.subscription.transition-check-interval}",
            fixedDelayString = "${app.subscription.transition-check-interval}")
    public void run() {
        alerts.runJob("subscription expiry", this::expire);
    }

    private void expire() {
        int changed = planService.expireEndedSubscriptions(Db.now());
        if (changed > 0) {
            log.info("{} subscription(s) expired", changed);
        }
    }
}
