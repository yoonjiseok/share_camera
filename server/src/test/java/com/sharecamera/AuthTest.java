package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockCookie;
import org.springframework.mock.web.MockHttpServletResponse;

/** Kakao login and the browser session: access token in the body, refresh token in a cookie. */
class AuthTest extends IntegrationTest {

    private static final Map<String, String> CSRF = Map.of("X-Requested-With", "sharecamera");

    @Test
    void firstLoginCreatesUserAndLaterLoginsFindTheSameUser() throws Exception {
        String kakaoUserId = uniqueProviderUserId();

        Session first = login(kakaoUserId);
        Session second = login(kakaoUserId);

        assertThat(first.isNewUser()).isTrue();
        assertThat(second.isNewUser()).isFalse();
        assertThat(second.userId()).isEqualTo(first.userId());
        assertThat(countIdentities(first.userId())).isEqualTo(1);

        Response me = get("/v1/me", first.accessToken());
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("id").asText()).isEqualTo(first.userId());
        assertThat(me.body().get("nickname").isNull()).isTrue();
        assertThat(me.body().get("profileColor").isNull()).isTrue();
        assertThat(me.body().get("ageConfirmed").asBoolean()).isFalse();
        assertThat(me.body().get("kakaoLinked").asBoolean()).isTrue();
        assertThat(me.body().get("hasPin").asBoolean()).isFalse();
    }

    @Test
    void theRefreshTokenIsOnlyInACookieScriptsCannotRead() throws Exception {
        MockHttpServletResponse response = kakaoLogin(uniqueProviderUserId());

        assertThat(json(response).has("refreshToken")).isFalse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        MockCookie cookie = (MockCookie) response.getCookie(REFRESH_COOKIE);
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Lax");
        assertThat(cookie.getPath()).isEqualTo("/v1/auth");
        // Default lifetime: one year.
        assertThat(cookie.getMaxAge()).isEqualTo(365 * 24 * 60 * 60);
        // Only the hash reaches the database.
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE token_hash = :token")
                        .param("token", cookie.getValue())
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void loginIsRejectedWhenKakaoDoesNotAcceptTheCode() throws Exception {
        Response response =
                post("/v1/auth/kakao", null, Map.of("code", "garbage", "redirectUri", REDIRECT_URI));
        assertError(response, 401, "UNAUTHORIZED");
        assertError(post("/v1/auth/kakao", null, Map.of("code", "valid:x")), 400, "VALIDATION");
        assertError(post("/v1/auth/kakao", null, Map.of("redirectUri", REDIRECT_URI)), 400, "VALIDATION");
    }

    @Test
    void theOldTokenLoginIsGone() throws Exception {
        Response response = post("/v1/auth/login", null, Map.of("provider", "kakao", "token", "valid:x"));
        assertThat(response.status()).isIn(401, 404);
    }

    @Test
    void protectedEndpointsRequireAValidAccessToken() throws Exception {
        assertError(get("/v1/me", null), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", "not-a-jwt"), 401, "UNAUTHORIZED");
        assertError(get("/v1/rooms", null), 401, "UNAUTHORIZED");
        // The cookie alone is not a login for the API.
        Session session = login(uniqueProviderUserId());
        MockHttpServletResponse withCookieOnly =
                exchange(HttpMethod.GET, "/v1/me", null, Map.of(), session.refreshToken());
        assertThat(withCookieOnly.getStatus()).isEqualTo(401);
    }

    @Test
    void refreshRotatesTheCookieAndExtendsIt() throws Exception {
        Session session = login(uniqueProviderUserId());
        jdbc.sql("UPDATE refresh_tokens SET expires_at = now() + interval '1 day' WHERE user_id = :id")
                .param("id", UUID.fromString(session.userId()))
                .update();

        MockHttpServletResponse refreshed = refresh(session.refreshToken());

        Session next = session(refreshed);
        assertThat(json(refreshed).has("refreshToken")).isFalse();
        assertThat(next.userId()).isEqualTo(session.userId());
        assertThat(next.refreshToken()).isNotEqualTo(session.refreshToken());
        assertThat(get("/v1/me", next.accessToken()).status()).isEqualTo(200);
        // The new token lives a full year from now.
        assertThat(jdbc.sql("""
                                SELECT count(*) FROM refresh_tokens
                                 WHERE user_id = :id AND revoked_at IS NULL AND expires_at > now() + interval '364 days'
                                """)
                        .param("id", UUID.fromString(session.userId()))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // The old refresh token no longer works; the new one does. A failure leaves the cookie alone,
        // so a second tab cannot wipe the cookie the first one just received.
        MockHttpServletResponse reused = refresh(session.refreshToken());
        assertError(asResponse(reused), 401, "REFRESH_RETRY");
        assertThat(reused.getCookie(REFRESH_COOKIE)).isNull();
        assertThat(refresh(next.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void refreshNeedsTheCookieAndDoesNotReadTheBody() throws Exception {
        Session session = login(uniqueProviderUserId());

        assertError(asResponse(refresh(null)), 401, "UNAUTHORIZED");
        assertError(
                asResponse(exchange(
                        HttpMethod.POST,
                        "/v1/auth/refresh",
                        Map.of("refreshToken", session.refreshToken()),
                        CSRF,
                        null)),
                401,
                "UNAUTHORIZED");
        assertThat(refresh(session.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void refreshAndLogoutNeedTheHeaderAForeignPageCannotSend() throws Exception {
        Session session = login(uniqueProviderUserId());

        for (String path : new String[] {"/v1/auth/refresh", "/v1/auth/logout"}) {
            MockHttpServletResponse forged =
                    exchange(HttpMethod.POST, path, null, Map.of(), session.refreshToken());
            assertError(asResponse(forged), 403, "FORBIDDEN");
            assertThat(forged.getCookie(REFRESH_COOKIE)).isNull();
        }
        // Nothing happened to the session.
        assertThat(refresh(session.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void logoutRevokesTheTokenAndClearsTheCookie() throws Exception {
        Session session = login(uniqueProviderUserId());

        MockHttpServletResponse response =
                exchange(HttpMethod.POST, "/v1/auth/logout", null, CSRF, session.refreshToken());

        assertThat(response.getStatus()).isEqualTo(204);
        Cookie cleared = response.getCookie(REFRESH_COOKIE);
        assertThat(cleared.getMaxAge()).isZero();
        assertThat(cleared.getValue()).isEmpty();
        assertThat(cleared.getPath()).isEqualTo("/v1/auth");
        assertError(asResponse(refresh(session.refreshToken())), 401, "UNAUTHORIZED");
        // Logging out without a session is fine.
        assertThat(exchange(HttpMethod.POST, "/v1/auth/logout", null, CSRF, null).getStatus())
                .isEqualTo(204);
    }

    @Test
    void profileUpdateValidatesInput() throws Exception {
        Session session = login(uniqueProviderUserId());

        Response updated = patch("/v1/me", session.accessToken(), Map.of("nickname", "  지수  ", "ageConfirmed", true));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("nickname").asText()).isEqualTo("지수");
        assertThat(updated.body().get("ageConfirmed").asBoolean()).isTrue();

        assertError(patch("/v1/me", session.accessToken(), Map.of("nickname", "   ")), 400, "VALIDATION");
        assertError(patch("/v1/me", session.accessToken(), Map.of("profileColor", "red")), 400, "VALIDATION");
        assertError(patch("/v1/me", session.accessToken(), Map.of("ageConfirmed", false)), 400, "VALIDATION");
    }

    @Test
    void withdrawErasesIdentityTokensAndPasswordAndBlanksNickname() throws Exception {
        String kakaoUserId = uniqueProviderUserId();
        Session session = login(kakaoUserId);
        patch("/v1/me", session.accessToken(), Map.of("nickname", "민지", "ageConfirmed", true));
        String roomId = createRoom(session, "탈퇴 테스트");
        // Written directly: a participant linked to Kakao cannot set a password through the API.
        jdbc.sql("UPDATE users SET pin_hash = 'x', pin_failed_count = 3, pin_locked_until = now() WHERE id = :id")
                .param("id", UUID.fromString(session.userId()))
                .update();
        String code = createInvite(session, roomId);

        MockHttpServletResponse response = exchange(
                HttpMethod.DELETE, "/v1/me", null, Map.of("Authorization", "Bearer " + session.accessToken()), null);

        assertThat(response.getStatus()).isEqualTo(204);
        assertThat(response.getCookie(REFRESH_COOKIE).getMaxAge()).isZero();
        UUID userId = UUID.fromString(session.userId());
        assertThat(countIdentities(session.userId())).isZero();
        assertThat(count("SELECT count(*) FROM refresh_tokens WHERE user_id = :id", userId)).isZero();
        assertThat(count(
                        "SELECT count(*) FROM users WHERE id = :id AND status = 'deleted'"
                                + " AND nickname IS NULL AND pin_hash IS NULL AND pin_failed_count = 0 AND pin_locked_until IS NULL AND deleted_at IS NOT NULL",
                        userId))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM room_members WHERE user_id = :id AND left_at IS NULL", userId))
                .isZero();
        assertThat(count("SELECT count(*) FROM rooms WHERE id = :id AND deleted_at IS NULL", UUID.fromString(roomId)))
                .isEqualTo(1);

        assertError(get("/v1/me", session.accessToken()), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(session.refreshToken())), 401, "UNAUTHORIZED");
        assertError(
                post("/v1/invites/" + code + "/recover", null, Map.of("userId", session.userId(), "pin", "482915")),
                401,
                "UNAUTHORIZED");
        // The same Kakao account can start over as a new user.
        assertThat(login(kakaoUserId).userId()).isNotEqualTo(session.userId());
    }

    private MockHttpServletResponse kakaoLogin(String kakaoUserId) throws Exception {
        return exchange(
                HttpMethod.POST,
                "/v1/auth/kakao",
                Map.of("code", "valid:" + kakaoUserId, "redirectUri", REDIRECT_URI),
                Map.of(),
                null);
    }

    private int countIdentities(String userId) {
        return count("SELECT count(*) FROM auth_identities WHERE user_id = :id", UUID.fromString(userId));
    }

    private int count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Integer.class).single();
    }
}
