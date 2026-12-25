package com.sharecamera.gathering;

import com.sharecamera.auth.AuthInterceptor;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GatheringController {

    public record StartGatheringRequest(String name) {}

    public record GatheringListResponse(List<GatheringResponse> gatherings) {}

    private final GatheringService gatheringService;
    private final GatheringNotifier gatheringNotifier;

    public GatheringController(GatheringService gatheringService, GatheringNotifier gatheringNotifier) {
        this.gatheringService = gatheringService;
        this.gatheringNotifier = gatheringNotifier;
    }

    @PostMapping("/v1/rooms/{roomId}/gatherings")
    public GatheringResponse start(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody(required = false) StartGatheringRequest request) {
        GatheringResponse gathering = gatheringService.start(userId, roomId, request == null ? null : request.name());
        // Called after the start transaction has committed.
        gatheringNotifier.gatheringStarted(gathering, userId);
        return gathering;
    }

    @PostMapping("/v1/gatherings/{gatheringId}/end")
    public GatheringResponse end(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("gatheringId") UUID gatheringId) {
        GatheringResponse gathering = gatheringService.end(userId, gatheringId);
        // Called after the end transaction has committed.
        gatheringNotifier.sendDueSummaries();
        return gathering;
    }

    @GetMapping("/v1/gatherings/{gatheringId}")
    public GatheringDetailResponse detail(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("gatheringId") UUID gatheringId) {
        return gatheringService.detail(userId, gatheringId);
    }

    @GetMapping("/v1/rooms/{roomId}/gatherings")
    public GatheringListResponse list(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return new GatheringListResponse(gatheringService.list(userId, roomId));
    }
}
