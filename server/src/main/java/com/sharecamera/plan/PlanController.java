package com.sharecamera.plan;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.payment.Prices;
import com.sharecamera.room.RoomDetailResponse;
import com.sharecamera.room.RoomService;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a signed-in participant may do with plans. Nothing here makes a room prepaid or
 * subscribed: that needs a confirmed payment (see {@link RoomPlanService}).
 */
@RestController
public class PlanController {

    public record EventDateRequest(LocalDate eventDate) {}

    public record PaidSubscriptionList(List<RoomPlanService.PaidSubscription> subscriptions) {}

    private final RoomPlanService planService;
    private final RoomService roomService;
    private final PlansResponse plans;

    public PlanController(
            RoomPlanService planService,
            RoomService roomService,
            RoomPlans rules,
            Prices prices,
            AppProperties properties) {
        this.planService = planService;
        this.roomService = roomService;
        AppProperties.Limit limit = properties.limit();
        AppProperties.Prepaid prepaid = properties.prepaid();
        this.plans = new PlansResponse(
                "KRW",
                true,
                new PlansResponse.Free(
                        rules.memberCap(RoomPlans.FREE, null),
                        limit.freePhotosPerGathering(),
                        (int) limit.freeRetention().toDays(),
                        (int) limit.lockedRetention().toDays(),
                        limit.freeGatheringStartsPerDay(),
                        limit.approachingAt()),
                new PlansResponse.Prepaid(
                        List.of(RoomPlans.TIER_SMALL, RoomPlans.TIER_MEDIUM, RoomPlans.TIER_LARGE).stream()
                                .map(tier -> new PlansResponse.Tier(tier, rules.tierCap(tier), prices.prepaid(tier)))
                                .toList(),
                        prepaid.maxPhotos(),
                        prepaid.maxPhotosPerUploader(),
                        prepaid.uploadDaysBefore(),
                        prepaid.uploadDaysAfter(),
                        (int) prepaid.retention().toDays()),
                new PlansResponse.Subscription(
                        rules.memberCap(RoomPlans.SUBSCRIPTION, null),
                        (int) properties.subscription().grace().toDays(),
                        prices.subscriptionMonthly(),
                        (int) properties.refund().subscriptionWindow().toDays()));
    }

    @GetMapping("/v1/plans")
    public PlansResponse plans() {
        return plans;
    }

    @GetMapping("/v1/me/subscriptions")
    public PaidSubscriptionList mine(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        return new PaidSubscriptionList(planService.paidBy(userId));
    }

    @PostMapping("/v1/rooms/{roomId}/subscription/cancel")
    public RoomPlanService.PaidSubscription cancel(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return planService.requestCancel(userId, roomId, Db.now());
    }

    @PutMapping("/v1/rooms/{roomId}/event-date")
    public RoomDetailResponse changeEventDate(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody EventDateRequest request) {
        planService.changeEventDate(userId, roomId, request.eventDate(), Db.now());
        return roomService.detail(userId, roomId);
    }
}
