package com.sharecamera.payment;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;

/** A refund {@link RefundPolicy} does not allow, with the rule that said no. */
public class RefundRefusedException extends ApiException {

    private final String reason;

    RefundRefusedException(String reason, String message) {
        super(ErrorCode.REFUND_NOT_ALLOWED, message);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
