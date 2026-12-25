package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Moves subscriptions to grace when the paid period is over, and to expired when grace is over. */
@Component
public class SubscriptionTransitionJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionTransitionJob.class);

    private final SubscriptionService subscriptionService;

    public SubscriptionTransitionJob(SubscriptionService subscriptionService) {
        this.subscriptionService = subscriptionService;
    }

    @Scheduled(
            initialDelayString = "${app.subscription.transition-check-interval}",
            fixedDelayString = "${app.subscription.transition-check-interval}")
    public void run() {
        int changed = subscriptionService.runTransitions(Db.now());
        if (changed > 0) {
            log.info("{} subscription(s) changed status", changed);
        }
    }
}
