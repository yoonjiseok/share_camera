package com.sharecamera.invite;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.auth.PinService;
import com.sharecamera.auth.RefreshCookie;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.room.RoomResponse;
import com.sharecamera.user.UserResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InviteController {

    public record JoinRequest(String nickname, String profileColor, Boolean ageConfirmed, String pin) {
        /** Keeps the password out of any log that prints the request. */
        @Override
        public String toString() {
            return "JoinRequest[***]";
        }
    }

    public record RecoverRequest(UUID userId, String pin) {
        @Override
        public String toString() {
            return "RecoverRequest[userId=" + userId + ", pin=***]";
        }
    }

    public record MembersWithPinResponse(List<PinService.PinMember> members) {}

    public record JoinResponse(String accessToken, UserResponse user, RoomResponse room) {}

    private final InviteService inviteService;
    private final RefreshCookie cookie;
    private final RateLimiter rateLimiter;

    public InviteController(InviteService inviteService, RefreshCookie cookie, RateLimiter rateLimiter) {
        this.inviteService = inviteService;
        this.cookie = cookie;
        this.rateLimiter = rateLimiter;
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

    /** Public: a participant without login joins and receives a session. */
    @PostMapping("/v1/invites/{code}/join")
    public JoinResponse join(
            @PathVariable("code") String code,
            @RequestBody JoinRequest request,
            HttpServletRequest http,
            HttpServletResponse response) {
        rateLimiter.guestJoin(http);
        InviteService.Joined joined =
                inviteService.join(
                code, request.nickname(), request.profileColor(), request.ageConfirmed(), request.pin());
        cookie.set(response, joined.session().refreshToken());
        return new JoinResponse(joined.session().accessToken(), joined.user(), joined.room());
    }

    /** Public: whom "전에 참여했어요" offers. */
    @GetMapping("/v1/invites/{code}/members-with-pin")
    public MembersWithPinResponse membersWithPin(
            @PathVariable("code") String code, HttpServletRequest http, HttpServletResponse response) {
        rateLimiter.recoveryMembers(http);
        response.setHeader("Cache-Control", "no-store");
        return new MembersWithPinResponse(inviteService.membersWithPin(code));
    }

    /** Public: the password is the login. */
    @PostMapping("/v1/invites/{code}/recover")
    public JoinResponse recover(
            @PathVariable("code") String code,
            @RequestBody RecoverRequest request,
            HttpServletRequest http,
            HttpServletResponse response) {
        rateLimiter.recovery(http);
        InviteService.Joined back = inviteService.recover(code, request.userId(), request.pin());
        cookie.set(response, back.session().refreshToken());
        return new JoinResponse(back.session().accessToken(), back.user(), back.room());
    }

    @PostMapping("/v1/invites/{code}/accept")
    public RoomResponse accept(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("code") String code) {
        return inviteService.accept(userId, code);
    }
}
