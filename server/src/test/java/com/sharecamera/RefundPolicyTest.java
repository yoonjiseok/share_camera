package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.payment.RefundPolicy;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** "환불": only before use. A subscription also only within 7 days of the payment. */
class RefundPolicyTest {

    private static final Instant PAID = Instant.parse("2026-10-01T00:00:00Z");
    private static final Duration WINDOW = Duration.ofDays(7);

    @Test
    void anUnusedPrepaidPaymentHasNoTimeLimit() {
        RefundPolicy.Decision decision = decide("prepaid", "paid", true, false, Duration.ofDays(400));

        assertThat(decision).isEqualTo(new RefundPolicy.Decision(true, null, null));
    }

    @Test
    void anUnusedSubscriptionPeriodCanBeRefundedUpToSevenDays() {
        assertThat(decide("subscription", "paid", true, false, WINDOW))
                .isEqualTo(new RefundPolicy.Decision(true, null, PAID.plus(WINDOW)));
        assertThat(decide("subscription", "paid", true, false, WINDOW.plusSeconds(1)))
                .isEqualTo(new RefundPolicy.Decision(false, "PERIOD_OVER", PAID.plus(WINDOW)));
    }

    @Test
    void aUsedOneCannot() {
        assertThat(decide("prepaid", "paid", true, true, Duration.ZERO).reason()).isEqualTo("PHOTO_UPLOADED");
        assertThat(decide("subscription", "paid", true, true, Duration.ZERO).reason()).isEqualTo("PHOTO_UPLOADED");
    }

    @Test
    void aGatheringStartedIsUseOfASubscriptionOnly() {
        assertThat(reason("subscription", false, true, false, Duration.ZERO)).isEqualTo("GATHERING_STARTED");
        assertThat(reason("prepaid", false, true, false, Duration.ZERO)).isNull();
    }

    @Test
    void aMemberWhoJoinedIsUseOfEitherKind() {
        for (String kind : new String[] {"prepaid", "subscription"}) {
            assertThat(reason(kind, false, false, true, Duration.ZERO)).isEqualTo("MEMBER_JOINED");
        }
    }

    @Test
    void theReasonsKeepTheirOrder() {
        assertThat(reason("subscription", true, true, true, WINDOW.plusSeconds(1))).isEqualTo("PHOTO_UPLOADED");
        assertThat(reason("subscription", false, true, true, WINDOW.plusSeconds(1))).isEqualTo("GATHERING_STARTED");
        assertThat(reason("subscription", false, false, true, WINDOW.plusSeconds(1))).isEqualTo("MEMBER_JOINED");
    }

    private static String reason(
            String kind, boolean used, boolean gatheringStarted, boolean memberJoined, Duration later) {
        RefundPolicy.Facts facts =
                new RefundPolicy.Facts(kind, "paid", PAID, true, false, used, gatheringStarted, memberJoined);
        return RefundPolicy.decide(facts, WINDOW, PAID.plus(later)).reason();
    }

    @Test
    void oneThatOpenedLockedPhotosCannot() {
        for (String kind : new String[] {"prepaid", "subscription"}) {
            RefundPolicy.Facts facts = new RefundPolicy.Facts(kind, "paid", PAID, true, true, false, false, false);

            assertThat(RefundPolicy.decide(facts, WINDOW, PAID).refundable()).isFalse();
            assertThat(RefundPolicy.decide(facts, WINDOW, PAID).reason()).isEqualTo("PHOTOS_UNLOCKED");
        }
    }

    @Test
    void onlyAPaidPaymentTheRoomStillRestsOn() {
        assertThat(decide("prepaid", "refunded", false, false, Duration.ZERO).reason()).isEqualTo("ALREADY_REFUNDED");
        assertThat(decide("prepaid", "cancelled", true, false, Duration.ZERO).reason()).isEqualTo("NOT_IN_FORCE");
        assertThat(decide("subscription", "paid", false, false, Duration.ZERO).reason()).isEqualTo("NOT_IN_FORCE");
    }

    private static RefundPolicy.Decision decide(
            String kind, String status, boolean inForce, boolean used, Duration later) {
        return RefundPolicy.decide(
                new RefundPolicy.Facts(kind, status, PAID, inForce, false, used, false, false), WINDOW, PAID.plus(later));
    }
}
