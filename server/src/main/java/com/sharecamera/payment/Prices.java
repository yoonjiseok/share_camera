package com.sharecamera.payment;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import com.sharecamera.plan.RoomPlans;
import org.springframework.stereotype.Component;

/** The configured prices, in KRW with VAT included. */
@Component
public class Prices {

    private final AppProperties.Price config;

    public Prices(AppProperties properties) {
        this.config = properties.price();
    }

    public int prepaid(String tier) {
        return switch (tier == null ? "" : tier) {
            case RoomPlans.TIER_SMALL -> config.prepaidSmall();
            case RoomPlans.TIER_MEDIUM -> config.prepaidMedium();
            case RoomPlans.TIER_LARGE -> config.prepaidLarge();
            default -> throw new ApiException(ErrorCode.VALIDATION, "인원 단계를 골라 주세요.");
        };
    }

    public int subscriptionMonthly() {
        return config.subscriptionMonthly();
    }
}
