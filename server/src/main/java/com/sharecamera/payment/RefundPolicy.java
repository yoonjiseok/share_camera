package com.sharecamera.payment;

import java.time.Duration;
import java.time.Instant;

/**
 * Whether a payment can be refunded in full (CLAUDE.md "환불"): only before use. There are no
 * partial refunds. Pure: the facts are read elsewhere, under the room lock when it matters.
 */
public final class RefundPolicy {

    public static final String ALREADY_REFUNDED = "ALREADY_REFUNDED";
    /** The room is not on this payment any more: the plan ended, or a later period was paid. */
    public static final String NOT_IN_FORCE = "NOT_IN_FORCE";
    /** The payment opened locked photos, which stay open. */
    public static final String PHOTOS_UNLOCKED = "PHOTOS_UNLOCKED";
    public static final String PHOTO_UPLOADED = "PHOTO_UPLOADED";
    /** A gathering was started in the room since a subscription period was paid. */
    public static final String GATHERING_STARTED = "GATHERING_STARTED";
    /** Someone other than the payer became a member of the room since the payment. */
    public static final String MEMBER_JOINED = "MEMBER_JOINED";
    /** A subscription period paid longer ago than the refund window. */
    public static final String PERIOD_OVER = "PERIOD_OVER";

    /**
     * @param inForce the room is on the plan this payment bought, and it is the latest one for it
     * @param unlockedPhotos the payment opened at least one locked photo
     * @param used a photo was completed that counts as use, taken out since or not: in the event
     *     gathering (prepaid), or in the room since the payment (subscription)
     * @param gatheringStarted subscription only: a gathering was started since the payment
     * @param memberJoined someone other than the payer came into the room since the payment,
     *     for the first time or again, whether or not they are still there
     */
    public record Facts(
            String kind,
            String status,
            Instant paidAt,
            boolean inForce,
            boolean unlockedPhotos,
            boolean used,
            boolean gatheringStarted,
            boolean memberJoined) {}

    /**
     * @param reason why not; null when refundable
     * @param deadline a subscription payment's last moment for a refund; null for prepaid,
     *     which has no time limit
     */
    public record Decision(boolean refundable, String reason, Instant deadline) {}

    private RefundPolicy() {}

    public static Decision decide(Facts facts, Duration subscriptionWindow, Instant now) {
        boolean subscription = facts.kind().equals("subscription");
        Instant deadline = subscription ? facts.paidAt().plus(subscriptionWindow) : null;
        String reason = null;
        if (facts.status().equals("refunded")) {
            reason = ALREADY_REFUNDED;
        } else if (!facts.status().equals("paid") || !facts.inForce()) {
            reason = NOT_IN_FORCE;
        } else if (facts.unlockedPhotos()) {
            reason = PHOTOS_UNLOCKED;
        } else if (facts.used()) {
            reason = PHOTO_UPLOADED;
        } else if (subscription && facts.gatheringStarted()) {
            reason = GATHERING_STARTED;
        } else if (facts.memberJoined()) {
            reason = MEMBER_JOINED;
        } else if (deadline != null && now.isAfter(deadline)) {
            reason = PERIOD_OVER;
        }
        return new Decision(reason == null, reason, deadline);
    }
}
