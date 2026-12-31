package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Requires "Authorization: Bearer <accessToken>" of a session that is still going on, and
 * exposes the user id and the session id as request attributes.
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ID = "userId";
    public static final String SESSION_ID = "sessionId";
    private static final String BEARER = "Bearer ";

    private final TokenService tokenService;
    private final SessionService sessions;

    public AuthInterceptor(TokenService tokenService, SessionService sessions) {
        this.tokenService = tokenService;
        this.sessions = sessions;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // Browsers send CORS preflight requests without credentials; they carry no user data.
        if (CorsUtils.isPreFlightRequest(request)) {
            return true;
        }
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER)) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "로그인이 필요해요.");
        }
        TokenService.AccessToken token = tokenService.parseAccessToken(header.substring(BEARER.length()).trim());
        UUID userId = token.userId();
        // Withdrawal, logout and a disconnected browser end the access token at once, not at
        // its expiry.
        if (!sessions.isLive(userId, token.sessionId())) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
        }
        request.setAttribute(USER_ID, userId);
        request.setAttribute(SESSION_ID, token.sessionId());
        return true;
    }
}
