package com.sharecamera.auth;

import com.sharecamera.config.AppProperties;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * The refresh token's cookie: unreadable by scripts, sent only to the auth endpoints, not sent
 * on cross-site requests, and only over https (except in the plain-http local preview).
 */
@Component
public class RefreshCookie {

    public static final String NAME = "refresh_token";
    private static final String PATH = "/v1/auth";

    private final Duration lifetime;
    private final boolean secure;

    public RefreshCookie(AppProperties properties, Environment environment) {
        this.lifetime = properties.auth().refreshTokenTtl();
        this.secure = !environment.acceptsProfiles(Profiles.of("local"));
    }

    public void set(HttpServletResponse response, String refreshToken) {
        write(response, refreshToken, lifetime);
    }

    public void clear(HttpServletResponse response) {
        write(response, "", Duration.ZERO);
    }

    private void write(HttpServletResponse response, String value, Duration maxAge) {
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                ResponseCookie.from(NAME, value)
                        .httpOnly(true)
                        .secure(secure)
                        .sameSite("Lax")
                        .path(PATH)
                        .maxAge(maxAge)
                        .build()
                        .toString());
        // The same answers carry tokens; no cache keeps them.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }
}
