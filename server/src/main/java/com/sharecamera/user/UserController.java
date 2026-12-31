package com.sharecamera.user;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.auth.ProviderUnlinkService;
import com.sharecamera.auth.RefreshCookie;
import com.sharecamera.auth.SessionService;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class UserController {

    public record UpdateMeRequest(String nickname, String profileColor, Boolean ageConfirmed) {}

    private final UserService userService;
    private final SessionService sessions;
    private final ProviderUnlinkService unlinkService;
    private final RefreshCookie cookie;

    public UserController(
            UserService userService,
            ProviderUnlinkService unlinkService,
            RefreshCookie cookie,
            SessionService sessions) {
        this.userService = userService;
        this.sessions = sessions;
        this.cookie = cookie;
        this.unlinkService = unlinkService;
    }

    @GetMapping("/v1/me")
    public MeResponse me(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestAttribute(AuthInterceptor.SESSION_ID) UUID sessionId) {
        return withSessions(userService.get(userId), sessionId);
    }

    @PatchMapping("/v1/me")
    public MeResponse updateMe(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestAttribute(AuthInterceptor.SESSION_ID) UUID sessionId,
            @RequestBody UpdateMeRequest request) {
        UserResponse user =
                userService.update(userId, request.nickname(), request.profileColor(), request.ageConfirmed());
        return withSessions(user, sessionId);
    }

    @DeleteMapping("/v1/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId, HttpServletResponse response) {
        userService.withdraw(userId);
        cookie.clear(response);
        // After the withdrawal committed; a provider failure is retried later and never fails this request.
        unlinkService.attemptForUser(userId);
    }

    private MeResponse withSessions(UserResponse user, UUID sessionId) {
        return new MeResponse(
                user.id(),
                user.nickname(),
                user.profileColor(),
                user.ageConfirmed(),
                user.kakaoLinked(),
                sessions.countOthers(user.id(), sessionId));
    }
}
