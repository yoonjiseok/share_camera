package com.sharecamera.payment;

import java.time.Instant;
import java.util.UUID;

/**
 * A payment as its payer sees it. Never sent to anyone else.
 *
 * @param roomDeleted the room's creator has deleted it; the payment stays as it was
 * @param kind prepaid / subscription
 * @param tier the prepaid tier bought; null for a subscription
 * @param amount KRW, VAT included
 * @param status paid / cancelled / refunded
 * @param refundReason why it cannot be refunded (see {@link RefundPolicy}); null when it can
 * @param refundDeadline a subscription payment's last moment for a refund; null for prepaid
 */
public record Payment(
        UUID paymentId,
        UUID roomId,
        String roomName,
        boolean roomDeleted,
        String kind,
        String tier,
        int amount,
        Instant paidAt,
        String status,
        Instant refundedAt,
        boolean refundable,
        String refundReason,
        Instant refundDeadline) {}
