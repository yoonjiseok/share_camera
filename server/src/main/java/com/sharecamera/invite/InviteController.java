package com.sharecamera.invite;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.room.RoomResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InviteController {

    private final InviteService inviteService;

    public InviteController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    @GetMapping("/v1/rooms/{roomId}/invite")
    public InviteService.InviteResponse current(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return inviteService.current(userId, roomId);
    }

    @PostMapping("/v1/rooms/{roomId}/invites")
    public InviteService.InviteResponse create(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("roomId") UUID roomId) {
        return inviteService.create(userId, roomId);
    }

    /** Public: no Authorization header required. */
    @GetMapping("/v1/invites/{code}")
    public InviteService.InvitePreviewResponse preview(@PathVariable("code") String code) {
        return inviteService.preview(code);
    }

    @PostMapping("/v1/invites/{code}/accept")
    public RoomResponse accept(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("code") String code) {
        return inviteService.accept(userId, code);
    }
}
