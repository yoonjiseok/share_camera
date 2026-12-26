package com.sharecamera.payment;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.Db;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** "결제 내역": only ever the caller's own payments. */
@RestController
public class PaymentController {

    private final Payments payments;

    public PaymentController(Payments payments) {
        this.payments = payments;
    }

    @GetMapping("/v1/me/payments")
    public Payments.Page mine(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return payments.paidBy(userId, cursor, limit, Db.now());
    }
}
