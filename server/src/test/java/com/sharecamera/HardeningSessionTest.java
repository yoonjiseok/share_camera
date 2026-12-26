package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.photo.DailyPhotoJobs;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/** Sessions around Kakao link and merge, logout and refresh-token reuse. */
class HardeningSessionTest extends HardeningSupport {

    private static final String PIN = "482915";

    @Autowired
    private DailyPhotoJobs dailyJobs;

    @Test
    void aRecoveredSessionEndsWhenTheOwnerLinksKakao() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session victim = newGuest("하객", roomId, owner);
        Session intruder = recoverAs(victim, createInvite(owner, roomId));

        Session linked = session(link(victim, uniqueProviderUserId()));

        assertError(asResponse(refresh(intruder.refreshToken())), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(victim.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(refresh(linked.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void aMergeDoesNotCarrySessionsIntoTheKakaoAccount() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String kakaoId = uniqueProviderUserId();
        Session account = login(kakaoId);
        Session victim = newGuest("하객", roomId, owner);
        Session intruder = recoverAs(victim, createInvite(owner, roomId));

        Session merged = session(link(victim, kakaoId));

        assertThat(merged.userId()).isEqualTo(account.userId());
        assertError(asResponse(refresh(intruder.refreshToken())), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(victim.refreshToken())), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(account.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(session(refresh(merged.refreshToken())).userId()).isEqualTo(account.userId());
    }

    @Test
    void aMergeIntoAnAccountBeingWithdrawnFails() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String kakaoId = uniqueProviderUserId();
        Session account = login(kakaoId);
        Session guest = newGuest("하객", roomId, owner);

        MockHttpServletResponse response = whileLocked(
                "SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE",
                uuid(account.userId()),
                () -> link(guest, kakaoId),
                () -> jdbc.sql("UPDATE users SET status = 'deleted', deleted_at = now() WHERE id = :id")
                        .param("id", uuid(account.userId()))
                        .update());

        assertError(asResponse(response), 400, "VALIDATION");
        assertThat(get("/v1/me", guest.accessToken()).status()).isEqualTo(200);
        assertThat(get("/v1/rooms/" + roomId, guest.accessToken()).status()).isEqualTo(200);
    }

    @Test
    void logoutEndsTheWholeBrowserSession() throws Exception {
        Session first = login(uniqueProviderUserId());
        Session next = session(refresh(first.refreshToken()));

        // A tab that still holds the earlier cookie logs out.
        exchange(HttpMethod.POST, "/v1/auth/logout", null, Map.of("X-Requested-With", "x"), first.refreshToken());

        assertError(asResponse(refresh(next.refreshToken())), 401, "UNAUTHORIZED");
    }

    @Test
    void twoTabsRefreshingTogetherStayLoggedIn() throws Exception {
        Session first = login(uniqueProviderUserId());
        Session next = session(refresh(first.refreshToken()));

        // The second tab's call with the same cookie, then its retry with the new one.
        assertError(asResponse(refresh(first.refreshToken())), 401, "REFRESH_RETRY");

        assertThat(refresh(next.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void anOldRefreshTokenUsedAgainEndsThatSessionOnly() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session first = login(kakaoId);
        Session otherBrowser = login(kakaoId);
        Session next = session(refresh(first.refreshToken()));
        Session latest = session(refresh(next.refreshToken()));
        theGracePasses(first);

        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");

        assertError(asResponse(refresh(latest.refreshToken())), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", latest.accessToken()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", otherBrowser.accessToken()).status()).isEqualTo(200);
        assertThat(refresh(otherBrowser.refreshToken()).getStatus()).isEqualTo(200);
    }

    // ---- a rotation whose answer was lost

    @Test
    void aLostAnswerDoesNotEndTheSessionHoweverOftenAndHoweverLate() throws Exception {
        Session first = login(uniqueProviderUserId());
        session(refresh(first.refreshToken()));
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() - interval '200 days'"
                        + " WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", uuid(first.userId()))
                .update();

        Session again = session(refresh(first.refreshToken()));
        theGracePasses(first);
        Session onceMore = session(refresh(first.refreshToken()));

        assertThat(get("/v1/me", onceMore.accessToken()).status()).isEqualTo(200);
        // Same session: the access token of an answer taken back is still of this browser.
        assertThat(get("/v1/me", again.accessToken()).status()).isEqualTo(200);
        Session next = session(refresh(onceMore.refreshToken()));
        assertThat(refresh(next.refreshToken()).getStatus()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = :id AND revoked_at IS NULL")
                .param("id", uuid(first.userId()))
                .query(Integer.class)
                .single()).isEqualTo(1);
    }

    @Test
    void presentingASupersededTokenEndsTheSession() throws Exception {
        Session first = login(uniqueProviderUserId());
        // The browser's token; someone else replays the one before it.
        Session browser = session(refresh(first.refreshToken()));
        theGracePasses(first);
        Session replayer = session(refresh(first.refreshToken()));

        // Within the grace it is only refused.
        assertError(asResponse(refresh(browser.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", replayer.accessToken()).status()).isEqualTo(200);
        theGracePasses(first);
        assertError(asResponse(refresh(browser.refreshToken())), 401, "UNAUTHORIZED");

        assertError(asResponse(refresh(replayer.refreshToken())), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", replayer.accessToken()), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");
    }

    @Test
    void aLoggedOutSessionCannotBeTakenBack() throws Exception {
        Session first = login(uniqueProviderUserId());
        Session next = session(refresh(first.refreshToken()));
        exchange(HttpMethod.POST, "/v1/auth/logout", null, Map.of("X-Requested-With", "x"), next.refreshToken());
        theGracePasses(first);

        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");
    }

    @Test
    void aTokenExchangedBeforeSuccessorsWereRecordedStillEndsItsSession() throws Exception {
        Session first = login(uniqueProviderUserId());
        Session next = session(refresh(first.refreshToken()));
        jdbc.sql("UPDATE refresh_tokens SET replaced_by = NULL WHERE user_id = :id")
                .param("id", uuid(first.userId()))
                .update();
        theGracePasses(first);

        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");

        assertError(asResponse(refresh(next.refreshToken())), 401, "UNAUTHORIZED");
    }

    @Test
    void thePurgeKeepsWhatASessionStillNeeds() throws Exception {
        Session lost = login(uniqueProviderUserId());
        session(refresh(lost.refreshToken()));
        Session first = login(uniqueProviderUserId());
        Session browser = session(refresh(first.refreshToken()));
        theGracePasses(first);
        Session replayer = session(refresh(first.refreshToken()));
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() - interval '60 days'"
                        + " WHERE user_id IN (:ids) AND revoked_at IS NOT NULL")
                .param("ids", List.of(uuid(lost.userId()), uuid(first.userId())))
                .update();

        dailyJobs.purgeHistory(Instant.now());

        assertThat(refresh(lost.refreshToken()).getStatus()).isEqualTo(200);
        assertError(asResponse(refresh(browser.refreshToken())), 401, "UNAUTHORIZED");
        assertError(asResponse(refresh(replayer.refreshToken())), 401, "UNAUTHORIZED");
    }

    // ---- an access token lasts no longer than its session

    @Test
    void anAccessTokenStopsAtLogout() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session first = login(kakaoId);
        Session otherBrowser = login(kakaoId);
        Session next = session(refresh(first.refreshToken()));
        // A rotation does not end the session.
        assertThat(get("/v1/me", first.accessToken()).status()).isEqualTo(200);

        exchange(HttpMethod.POST, "/v1/auth/logout", null, Map.of("X-Requested-With", "x"), next.refreshToken());

        assertError(get("/v1/me", first.accessToken()), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", next.accessToken()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", otherBrowser.accessToken()).status()).isEqualTo(200);
    }

    @Test
    void anAccessTokenStopsWhenItsRefreshTokenExpired() throws Exception {
        Session session = login(uniqueProviderUserId());
        jdbc.sql("UPDATE refresh_tokens SET expires_at = now() - interval '1 minute' WHERE user_id = :id")
                .param("id", uuid(session.userId()))
                .update();

        assertError(get("/v1/me", session.accessToken()), 401, "UNAUTHORIZED");
    }

    @Test
    void changingThePasswordCutsTheOtherBrowsersAtOnceAndKeepsTheCallers() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session mine = newGuest("하객", roomId, owner);
        Session other = recoverAs(mine, createInvite(owner, roomId));
        assertThat(get("/v1/me", other.accessToken()).status()).isEqualTo(200);

        assertThat(put("/v1/me/pin", mine.accessToken(), Map.of("pin", "739154")).status()).isEqualTo(204);

        assertError(get("/v1/me", other.accessToken()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", mine.accessToken()).status()).isEqualTo(200);
        assertThat(refresh(mine.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void linkingKakaoCutsEveryEarlierAccessToken() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        String kakaoId = uniqueProviderUserId();
        Session account = login(kakaoId);
        Session guest = newGuest("하객", roomId, owner);
        Session other = recoverAs(guest, createInvite(owner, roomId));

        Session merged = session(link(guest, kakaoId));

        assertError(get("/v1/me", guest.accessToken()), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", other.accessToken()), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", account.accessToken()), 401, "UNAUTHORIZED");
        assertThat(get("/v1/me", merged.accessToken()).status()).isEqualTo(200);
    }

    /** Every exchange of this user's tokens so far is older than the reuse grace. */
    private void theGracePasses(Session user) {
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = revoked_at - interval '1 minute'"
                        + " WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", uuid(user.userId()))
                .update();
    }

    private Session recoverAs(Session member, String code) throws Exception {
        assertThat(put("/v1/me/pin", member.accessToken(), Map.of("pin", PIN)).status())
                .isEqualTo(204);
        return session(exchange(
                HttpMethod.POST,
                "/v1/invites/" + code + "/recover",
                Map.of("userId", member.userId(), "pin", PIN),
                Map.of(),
                null));
    }

    private MockHttpServletResponse link(Session user, String kakaoId) throws Exception {
        return exchange(
                HttpMethod.POST,
                "/v1/me/kakao",
                Map.of("code", "valid:" + kakaoId, "redirectUri", REDIRECT_URI),
                Map.of("Authorization", "Bearer " + user.accessToken()),
                null);
    }
}
