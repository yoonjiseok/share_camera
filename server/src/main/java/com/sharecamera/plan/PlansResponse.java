package com.sharecamera.plan;

import java.util.List;

/**
 * The prices and numbers the plan screens show. Public.
 *
 * @param currency of every price
 * @param vatIncluded prices include VAT
 */
public record PlansResponse(
        String currency, boolean vatIncluded, Free free, Prepaid prepaid, Subscription subscription) {

    /**
     * @param gatheringStartsPerDay gatherings that can be started per Korean day
     * @param limitWarningAt photos from which a gathering is close to its limit
     */
    public record Free(
            int maxMembers,
            int photosPerGathering,
            int photoRetentionDays,
            int lockRetentionDays,
            int gatheringStartsPerDay,
            int limitWarningAt) {}

    public record Tier(String tier, int maxMembers, int price) {}

    /**
     * @param uploadDaysBefore uploads open this many days before the event
     * @param uploadDaysAfter and close at the end of this day after it
     * @param keepDays photos are kept this long after the upload period ended
     */
    public record Prepaid(
            List<Tier> tiers,
            int maxPhotos,
            int maxPhotosPerUploader,
            int uploadDaysBefore,
            int uploadDaysAfter,
            int keepDays) {}

    /**
     * @param graceDays photos stay downloadable this long after a subscription ended
     * @param refundDays an unused period can be refunded this long after it was paid
     */
    public record Subscription(int maxMembers, int graceDays, int monthlyPrice, int refundDays) {}
}
