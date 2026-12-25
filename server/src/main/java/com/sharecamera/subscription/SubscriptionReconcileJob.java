package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Re-checks subscriptions at or past their period end with RevenueCat. Does nothing without an API key. */
@Component
public class SubscriptionReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionReconcileJob.class);

    private final SubscriptionReconciler reconciler;

    public SubscriptionReconcileJob(SubscriptionReconciler reconciler) {
        this.reconciler = reconciler;
    }

    @Scheduled(
            initialDelayString = "${app.subscription.reconcile-interval}",
            fixedDelayString = "${app.subscription.reconcile-interval}")
    public void run() {
        int changed = reconciler.reconcile(Db.now());
        if (changed > 0) {
            log.info("Reconciliation with RevenueCat changed {} subscription(s)", changed);
        }
    }
}
