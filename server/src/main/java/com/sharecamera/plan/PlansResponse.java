package com.sharecamera.plan;

import java.util.List;

/** The numbers the plan screens show. There are no prices yet. */
public record PlansResponse(Free free, Prepaid prepaid, Subscription subscription) {

    public record Free(int maxMembers, int photosPerGathering, int photoRetentionDays, int lockRetentionDays) {}

    public record Tier(String tier, int maxMembers) {}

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

    /** @param graceDays photos stay downloadable this long after a subscription ended */
    public record Subscription(int maxMembers, int graceDays) {}
}
