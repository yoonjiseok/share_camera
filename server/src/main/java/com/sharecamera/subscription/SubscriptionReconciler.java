package com.sharecamera.subscription;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.subscription.RevenueCatClient.StoreSubscription;
import com.sharecamera.subscription.SubscriptionService.ActivationResult;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Safety net for missed webhooks: re-checks each person's subscription whose paid period is
 * over (still active, or expired recently) with RevenueCat and applies the same changes the
 * webhook would have: a later period end is a renewal ({@link SubscriptionService#activate}),
 * an expiry in the past ends the paid period ({@link SubscriptionService#lapse}).
 */
@Service
public class SubscriptionReconciler {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionReconciler.class);
    private static final int MAX_PER_RUN = 200;

    private record Candidate(
            UUID id, UUID userId, String store, String productId, String storeRef, String status, Instant periodEnd) {}

    private final JdbcClient jdbc;
    private final RevenueCatClient revenueCat;
    private final SubscriptionService subscriptionService;
    private final Duration lapsedWindow;
    private final Duration periodEndSlack;

    public SubscriptionReconciler(
            JdbcClient jdbc,
            RevenueCatClient revenueCat,
            SubscriptionService subscriptionService,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.revenueCat = revenueCat;
        this.subscriptionService = subscriptionService;
        this.lapsedWindow = properties.subscription().reconcileLapsedWindow();
        this.periodEndSlack = properties.subscription().periodEndSlack();
    }

    /** @return number of subscriptions whose state changed */
    public int reconcile(Instant now) {
        if (!revenueCat.enabled()) {
            return 0;
        }
        List<Candidate> candidates = jdbc.sql("""
                        SELECT s.id, s.user_id, s.store, s.product_id, s.store_ref, s.status, s.current_period_end
                          FROM subscriptions s
                          JOIN users u ON u.id = s.user_id AND u.status = 'active'
                         WHERE (s.status = 'active' AND s.current_period_end <= :now)
                            OR (s.status = 'expired' AND s.current_period_end >= :lapsedFrom
                                AND NOT EXISTS (SELECT 1 FROM subscriptions a
                                                 WHERE a.user_id = s.user_id AND a.status = 'active'))
                         ORDER BY s.current_period_end, s.id
                         LIMIT :limit
                        """)
                .param("now", Db.ts(now))
                .param("lapsedFrom", Db.ts(now.minus(lapsedWindow)))
                .param("limit", MAX_PER_RUN)
                .query((rs, n) -> new Candidate(
                        Db.uuid(rs, "id"),
                        Db.uuid(rs, "user_id"),
                        rs.getString("store"),
                        rs.getString("product_id"),
                        rs.getString("store_ref"),
                        rs.getString("status"),
                        Db.instant(rs, "current_period_end")))
                .list();
        int changed = 0;
        for (Candidate candidate : candidates) {
            try {
                if (reconcileOne(candidate, now)) {
                    changed++;
                }
            } catch (RuntimeException e) {
                // One unreachable call must not stop the others; the next run tries again.
                log.warn("Reconciling subscription {} failed: {}", candidate.id(), e.getClass().getSimpleName());
            }
        }
        return changed;
    }

    private boolean reconcileOne(Candidate candidate, Instant now) {
        Optional<StoreSubscription> found =
                revenueCat.findSubscription(candidate.userId().toString(), candidate.productId());
        if (found.isEmpty() || !candidate.store().equals(found.get().store())) {
            log.warn("Subscription {} not found at RevenueCat for its user, product and store", candidate.id());
            return false;
        }
        Instant expiresAt = found.get().expiresAt();
        if (expiresAt.isAfter(now)) {
            // Paid beyond what we recorded: a renewal (or re-purchase) whose webhook did not arrive.
            ActivationResult result = subscriptionService.activate(
                    candidate.userId(),
                    candidate.store(),
                    candidate.productId(),
                    candidate.storeRef(),
                    expiresAt,
                    now);
            if (result == ActivationResult.ACTIVATED || result == ActivationResult.RENEWED) {
                return true;
            }
            log.warn("Subscription {} is paid at RevenueCat but could not be applied: {}", candidate.id(), result);
            return false;
        }
        // RevenueCat agrees that the paid period is over. Like the time-based transition,
        // wait for the slack first: the store may still be renewing.
        return candidate.status().equals("active")
                && !expiresAt.isAfter(now.minus(periodEndSlack))
                && subscriptionService.lapse(candidate.store(), candidate.storeRef(), expiresAt, now);
    }
}
