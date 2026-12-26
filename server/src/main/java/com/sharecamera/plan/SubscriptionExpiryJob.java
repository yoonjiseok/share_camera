package com.sharecamera.plan;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Hourly: subscriptions whose paid period is over become expired. */
@Component
public class SubscriptionExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionExpiryJob.class);

    private final RoomPlanService planService;

    public SubscriptionExpiryJob(RoomPlanService planService) {
        this.planService = planService;
    }

    @Scheduled(
            initialDelayString = "${app.subscription.transition-check-interval}",
            fixedDelayString = "${app.subscription.transition-check-interval}")
    public void run() {
        int changed = planService.expireEndedSubscriptions(Db.now());
        if (changed > 0) {
            log.info("{} subscription(s) expired", changed);
        }
    }
}
