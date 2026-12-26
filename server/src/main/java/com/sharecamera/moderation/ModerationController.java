package com.sharecamera.moderation;

import com.sharecamera.auth.AuthInterceptor;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ModerationController {

    public record RemovePhotosRequest(List<UUID> photoIds) {}

    public record RemovedPhotosResponse(int removedCount) {}

    public record KickRequest(Boolean removePhotos) {}

    public record KickedListResponse(List<ModerationService.KickedParticipant> participants) {}

    private final ModerationService moderation;

    public ModerationController(ModerationService moderation) {
        this.moderation = moderation;
    }

    @PostMapping("/v1/rooms/{roomId}/photos/remove")
    public RemovedPhotosResponse removePhotos(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @RequestBody RemovePhotosRequest request) {
        return new RemovedPhotosResponse(moderation.removePhotos(userId, roomId, request.photoIds()));
    }

    @PostMapping("/v1/rooms/{roomId}/members/{userId}/photos/remove")
    public RemovedPhotosResponse removeAllOf(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @PathVariable("userId") UUID participantId) {
        return new RemovedPhotosResponse(moderation.removeAllOf(userId, roomId, participantId));
    }

    @PostMapping("/v1/rooms/{roomId}/members/{userId}/kick")
    public ModerationService.KickResult kick(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @PathVariable("userId") UUID participantId,
            @RequestBody(required = false) KickRequest request) {
        boolean removePhotos = request != null && Boolean.TRUE.equals(request.removePhotos());
        return moderation.kick(userId, roomId, participantId, removePhotos);
    }

    @DeleteMapping("/v1/rooms/{roomId}/members/{userId}/kick")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unkick(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @PathVariable("roomId") UUID roomId,
            @PathVariable("userId") UUID participantId) {
        moderation.unkick(userId, roomId, participantId);
    }

    @GetMapping("/v1/rooms/{roomId}/kicked")
    public KickedListResponse kicked(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return new KickedListResponse(moderation.kicked(userId, roomId));
    }
}
