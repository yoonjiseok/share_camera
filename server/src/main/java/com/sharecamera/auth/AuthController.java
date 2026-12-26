package com.sharecamera.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.user.UserResponse;
import com.sharecamera.user.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {

    public record KakaoRequest(String code, String redirectUri) {}

    public record SessionResponse(String accessToken, UserResponse user) {}

    public record KakaoLoginResponse(
            String accessToken,
            UserResponse user,
            // Explicit name: Jackson would otherwise treat the "is" accessor as property "newUser".
            @JsonProperty("isNewUser") boolean isNewUser) {}

    public record KakaoLinkResponse(String accessToken, UserResponse user, boolean merged) {}

    public record PinRequest(String pin) {
        /** Keeps the password out of any log that prints the request. */
        @Override
        public String toString() {
            return "PinRequest[pin=***]";
        }
    }

    /**
     * Required on the two calls that act on the cookie alone. A page of another origin cannot
     * send a custom header without a CORS preflight, which only configured origins pass.
     */
    private static final String CSRF_HEADER = "X-Requested-With";

    private final AuthService authService;
    private final SessionService sessions;
    private final RefreshCookie cookie;
    private final UserService userService;
    private final RateLimiter rateLimiter;
    private final PinService pins;

    public AuthController(
            AuthService authService,
            SessionService sessions,
            RefreshCookie cookie,
            UserService userService,
            RateLimiter rateLimiter,
            PinService pins) {
        this.pins = pins;
        this.authService = authService;
        this.sessions = sessions;
        this.cookie = cookie;
        this.userService = userService;
        this.rateLimiter = rateLimiter;
    }

    /** Public. */
    @PostMapping("/v1/auth/kakao")
    public KakaoLoginResponse kakaoLogin(
            @RequestBody KakaoRequest request, HttpServletRequest http, HttpServletResponse response) {
        rateLimiter.kakaoLogin(http);
        AuthService.KakaoLogin login = authService.login(request.code(), request.redirectUri());
        cookie.set(response, login.session().refreshToken());
        return new KakaoLoginResponse(
                login.session().accessToken(), userService.get(login.session().userId()), login.isNewUser());
    }

    @PostMapping("/v1/me/kakao")
    public KakaoLinkResponse kakaoLink(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestBody KakaoRequest request,
            HttpServletResponse response) {
        AuthService.KakaoLink link = authService.link(userId, request.code(), request.redirectUri());
        cookie.set(response, link.session().refreshToken());
        return new KakaoLinkResponse(
                link.session().accessToken(), userService.get(link.session().userId()), link.merged());
    }

    /** Sets or changes the caller's 6-digit password. */
    @PutMapping("/v1/me/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setPin(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestAttribute(name = AuthInterceptor.SESSION_ID, required = false) UUID sessionId,
            @RequestBody PinRequest request) {
        rateLimiter.setPin(userId);
        pins.set(userId, request.pin(), sessionId);
    }

    @DeleteMapping("/v1/me/pin")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removePin(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId,
            @RequestAttribute(name = AuthInterceptor.SESSION_ID, required = false) UUID sessionId) {
        pins.remove(userId, sessionId);
    }

    /** A failure leaves the cookie alone: another tab may just have received a new one. */
    @PostMapping("/v1/auth/refresh")
    public SessionResponse refresh(
            @RequestHeader(name = CSRF_HEADER, required = false) String requestedWith,
            @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken,
            HttpServletResponse response) {
        requireOwnPage(requestedWith);
        return respond(sessions.rotate(refreshToken), response);
    }

    @PostMapping("/v1/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(
            @RequestHeader(name = CSRF_HEADER, required = false) String requestedWith,
            @CookieValue(name = RefreshCookie.NAME, required = false) String refreshToken,
            HttpServletResponse response) {
        requireOwnPage(requestedWith);
        sessions.revoke(refreshToken);
        cookie.clear(response);
    }

    private SessionResponse respond(SessionService.Session session, HttpServletResponse response) {
        cookie.set(response, session.refreshToken());
        return new SessionResponse(session.accessToken(), userService.get(session.userId()));
    }

    private static void requireOwnPage(String requestedWith) {
        if (requestedWith == null || requestedWith.isBlank()) {
            throw new ApiException(ErrorCode.FORBIDDEN, "요청을 처리할 수 없어요.");
        }
    }
}
