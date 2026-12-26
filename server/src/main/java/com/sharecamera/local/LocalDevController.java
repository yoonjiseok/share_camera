package com.sharecamera.local;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.Db;
import com.sharecamera.plan.RoomPlanService;
import com.sharecamera.room.RoomDetailResponse;
import com.sharecamera.room.RoomService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Local browser preview only: changes a room's plan without a payment, so the paid screens
 * can be tried. Exists solely with the "local" Spring profile; without it this controller is
 * not registered and the paths answer 404. Only the room's creator may call them.
 */
@RestController
@Profile("local")
public class LocalDevController {

    public record DevPrepaidRequest(String tier, LocalDate eventDate) {}

    public record DevEventDateRequest(LocalDate eventDate) {}

    private static final Duration DEV_PERIOD = Duration.ofDays(30);

    private final RoomPlanService planService;
    private final RoomService roomService;

    public LocalDevController(RoomPlanService planService, RoomService roomService) {
        this.planService = planService;
        this.roomService = roomService;
    }

    @PostMapping("/v1/dev/rooms/{roomId}/prepaid")
    public RoomDetailResponse activatePrepaid(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody DevPrepaidRequest request) {
        planService.activatePrepaid(userId, roomId, request.tier(), request.eventDate(), Db.now());
        return roomService.detail(userId, roomId);
    }

    @PutMapping("/v1/dev/rooms/{roomId}/prepaid/event-date")
    public RoomDetailResponse moveEventDate(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody DevEventDateRequest request) {
        planService.moveEventDateForPreview(userId, roomId, request.eventDate(), Db.now());
        return roomService.detail(userId, roomId);
    }

    @PostMapping("/v1/dev/rooms/{roomId}/subscription")
    public RoomDetailResponse startSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        Instant now = Db.now();
        planService.startSubscription(userId, roomId, now.plus(DEV_PERIOD), now);
        return roomService.detail(userId, roomId);
    }

    @PostMapping("/v1/dev/rooms/{roomId}/subscription/expire")
    public RoomDetailResponse expireSubscription(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        planService.expireNowForPreview(userId, roomId, Db.now());
        return roomService.detail(userId, roomId);
    }
}
