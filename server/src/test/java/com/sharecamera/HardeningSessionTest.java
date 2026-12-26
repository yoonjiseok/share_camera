package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;

/** Sessions around Kakao link and merge, logout and refresh-token reuse. */
class HardeningSessionTest extends HardeningSupport {

    private static final String PIN = "482915";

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
        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");

        assertThat(refresh(next.refreshToken()).getStatus()).isEqualTo(200);
    }

    @Test
    void anOldRefreshTokenUsedAgainEndsThatSessionOnly() throws Exception {
        String kakaoId = uniqueProviderUserId();
        Session first = login(kakaoId);
        Session otherBrowser = login(kakaoId);
        Session next = session(refresh(first.refreshToken()));
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() - interval '1 minute'"
                        + " WHERE user_id = :id AND revoked_at IS NOT NULL")
                .param("id", uuid(first.userId()))
                .update();

        assertError(asResponse(refresh(first.refreshToken())), 401, "UNAUTHORIZED");

        assertError(asResponse(refresh(next.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(refresh(otherBrowser.refreshToken()).getStatus()).isEqualTo(200);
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
