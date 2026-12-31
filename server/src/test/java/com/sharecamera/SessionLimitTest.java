package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.auth.SessionService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/** "Sign out my other browsers", their count, and the cap on live sessions per participant. */
class SessionLimitTest extends HardeningSupport {

    @Autowired
    private SessionService sessionService;

    // ---- logout-others

    @Test
    void theOtherSessionsEndAtOnceAndTheCallingBrowserStays() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        Session phone = login(kakaoId);
        Session pc = login(kakaoId);
        Session stranger = login(uniqueProviderUserId());
        Session strangerToo = login(uniqueProviderUserId());

        MockHttpServletResponse response = logoutOthers(mine);

        assertThat(response.getStatus()).isEqualTo(204);
        assertThat(response.getCookie(REFRESH_COOKIE)).isNull();
        for (Session other : List.of(phone, pc)) {
            assertError(get("/v1/me", other.accessToken()), 401, "UNAUTHORIZED");
            assertError(asResponse(refresh(other.refreshToken())), 401, "UNAUTHORIZED");
        }
        assertThat(get("/v1/me", mine.accessToken()).status()).isEqualTo(200);
        assertThat(refresh(mine.refreshToken()).getStatus()).isEqualTo(200);
        for (Session other : List.of(stranger, strangerToo)) {
            assertThat(get("/v1/me", other.accessToken()).status()).isEqualTo(200);
            assertThat(refresh(other.refreshToken()).getStatus()).isEqualTo(200);
        }
    }

    @Test
    void repeatingIsHarmless() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        login(kakaoId);

        assertThat(logoutOthers(mine).getStatus()).isEqualTo(204);
        assertThat(logoutOthers(mine).getStatus()).isEqualTo(204);

        assertThat(refresh(mine.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void theCookieHasToIdentifyTheCallersSession() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        Session other = login(kakaoId);
        Session stranger = login(uniqueProviderUserId());
        Session gone = login(kakaoId);
        exchange(HttpMethod.POST, "/v1/auth/logout", null, Map.of("X-Requested-With", "x"), gone.refreshToken());

        for (String cookie : new String[] {null, "", "unknown", stranger.refreshToken(), gone.refreshToken()}) {
            assertError(asResponse(logoutOthers(mine.accessToken(), cookie, "x")), 401, "UNAUTHORIZED");
        }

        assertThat(get("/v1/me", other.accessToken()).status()).isEqualTo(200);
        assertThat(get("/v1/me", stranger.accessToken()).status()).isEqualTo(200);
    }

    @Test
    void theCsrfHeaderAndAnAccessTokenAreRequired() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        Session other = login(kakaoId);

        assertError(asResponse(logoutOthers(mine.accessToken(), mine.refreshToken(), null)), 403, "FORBIDDEN");
        assertError(asResponse(logoutOthers(null, mine.refreshToken(), "x")), 401, "UNAUTHORIZED");

        assertThat(get("/v1/me", other.accessToken()).status()).isEqualTo(200);
    }

    @Test
    void aBrowserThatLostARotationsAnswerIsStillIdentified() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        Session other = login(kakaoId);
        Session next = session(refresh(mine.refreshToken()));

        assertThat(logoutOthers(mine).getStatus()).isEqualTo(204);

        assertError(get("/v1/me", other.accessToken()), 401, "UNAUTHORIZED");
        assertThat(refresh(next.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void aCookieWhoseSuccessorWasUsedEndsNothing() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        Session other = login(kakaoId);
        Session latest = session(refresh(session(refresh(mine.refreshToken())).refreshToken()));

        // Within the reuse grace the answer is the one refresh gives.
        assertError(asResponse(logoutOthers(latest.accessToken(), mine.refreshToken(), "x")), 401, "REFRESH_RETRY");
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = revoked_at - interval '1 minute'"
                        + " WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", uuid(mine.userId()))
                .update();
        assertError(asResponse(logoutOthers(latest.accessToken(), mine.refreshToken(), "x")), 401, "UNAUTHORIZED");

        assertThat(get("/v1/me", other.accessToken()).status()).isEqualTo(200);
        assertThat(refresh(latest.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void meCountsTheOtherLiveSessions() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session mine = login(kakaoId);
        assertThat(others(mine)).isZero();
        Session phone = login(kakaoId);
        Session expired = login(kakaoId);
        login(uniqueProviderUserId());
        session(refresh(phone.refreshToken()));
        assertThat(others(mine)).isEqualTo(2);
        jdbc.sql("UPDATE refresh_tokens SET expires_at = now() - interval '1 minute' WHERE token_hash = :hash")
                .param("hash", com.sharecamera.common.Secrets.hash(expired.refreshToken()))
                .update();
        assertThat(others(mine)).isEqualTo(1);
        assertThat(patch("/v1/me", mine.accessToken(), Map.of("profileColor", "#112233"))
                        .body().get("otherSessionCount").asInt())
                .isEqualTo(1);

        logoutOthers(mine);

        assertThat(others(mine)).isZero();
    }

    // ---- the cap (default 10)

    @Test
    void theEleventhLoginEndsTheLeastRecentlyUsedSessionOnly() throws Exception {
        String kakaoId = uniqueProviderUserId();
        List<Session> sessions = logins(kakaoId, 10);
        Session stranger = login(uniqueProviderUserId());
        // The first one was used since, so the second is now the least recently used.
        Session first = session(refresh(sessions.get(0).refreshToken()));

        Session eleventh = login(kakaoId);

        assertError(get("/v1/me", sessions.get(1).accessToken()), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(sessions.get(1).refreshToken())), 401, "UNAUTHORIZED");
        for (Session kept : sessions.subList(2, 10)) {
            assertThat(get("/v1/me", kept.accessToken()).status()).isEqualTo(200);
        }
        assertThat(get("/v1/me", first.accessToken()).status()).isEqualTo(200);
        assertThat(get("/v1/me", eleventh.accessToken()).status()).isEqualTo(200);
        assertThat(get("/v1/me", stranger.accessToken()).status()).isEqualTo(200);
        assertThat(liveSessions(eleventh)).isEqualTo(10);
    }

    @Test
    void linkingKakaoAgainCountsAsANewSession() throws Exception {
        String kakaoId = uniqueProviderUserId();
        List<Session> sessions = logins(kakaoId, 10);

        Session linked = session(exchange(
                HttpMethod.POST,
                "/v1/me/kakao",
                Map.of("code", "valid:" + kakaoId, "redirectUri", REDIRECT_URI),
                Map.of("Authorization", "Bearer " + sessions.get(9).accessToken()),
                null));

        assertError(get("/v1/me", sessions.get(0).accessToken()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", linked.accessToken()).status()).isEqualTo(200);
        assertThat(liveSessions(linked)).isEqualTo(10);
    }

    @Test
    void rotatingOneSessionEndsNothing() throws Exception {
        String kakaoId = uniqueProviderUserId();
        List<Session> sessions = logins(kakaoId, 10);

        Session rotating = sessions.get(9);
        for (int i = 0; i < 20; i++) {
            rotating = session(refresh(rotating.refreshToken()));
        }

        for (Session kept : sessions) {
            assertThat(get("/v1/me", kept.accessToken()).status()).isEqualTo(200);
        }
        assertThat(liveSessions(rotating)).isEqualTo(10);
    }

    @Test
    void concurrentLoginsDoNotPassTheCap() throws Exception {
        Session first = login(uniqueProviderUserId());
        for (int i = 0; i < 8; i++) {
            sessionService.issue(uuid(first.userId()));
        }
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 5; round++) {
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> done = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    done.add(pool.submit(() -> {
                        start.await();
                        return sessionService.issue(uuid(first.userId()));
                    }));
                }
                start.countDown();
                for (Future<?> one : done) {
                    one.get(30, TimeUnit.SECONDS);
                }
                assertThat(liveSessions(first)).isEqualTo(10);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Session> logins(String kakaoId, int count) throws Exception {
        List<Session> sessions = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            sessions.add(login(kakaoId));
        }
        return sessions;
    }

    private int liveSessions(Session user) {
        return jdbc.sql("SELECT count(DISTINCT session_id) FROM refresh_tokens"
                        + " WHERE user_id = :id AND revoked_at IS NULL AND expires_at > now()")
                .param("id", uuid(user.userId()))
                .query(Integer.class)
                .single();
    }

    private int others(Session user) throws Exception {
        Response response = get("/v1/me", user.accessToken());
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().hasNonNull("otherSessionCount")).isTrue();
        return response.body().get("otherSessionCount").asInt();
    }

    private MockHttpServletResponse logoutOthers(Session user) throws Exception {
        return logoutOthers(user.accessToken(), user.refreshToken(), "x");
    }

    private MockHttpServletResponse logoutOthers(String accessToken, String cookie, String requestedWith)
            throws Exception {
        Map<String, String> headers = new java.util.HashMap<>();
        if (accessToken != null) {
            headers.put("Authorization", "Bearer " + accessToken);
        }
        if (requestedWith != null) {
            headers.put("X-Requested-With", requestedWith);
        }
        return exchange(HttpMethod.POST, "/v1/auth/logout-others", null, headers, cookie);
    }
}
