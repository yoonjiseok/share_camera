package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class AuthTest extends IntegrationTest {

    @Test
    void firstLoginCreatesUserAndLaterLoginsFindTheSameUser() throws Exception {
        String providerUserId = uniqueProviderUserId();

        Session first = login("kakao", providerUserId);
        Session second = login("kakao", providerUserId);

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
    }

    @Test
    void sameProviderUserIdUnderDifferentProvidersAreDifferentUsers() throws Exception {
        String providerUserId = uniqueProviderUserId();

        Session kakao = login("kakao", providerUserId);
        Session apple = login("apple", providerUserId);

        assertThat(apple.isNewUser()).isTrue();
        assertThat(apple.userId()).isNotEqualTo(kakao.userId());
    }

    @Test
    void loginIsRejectedWhenProviderDoesNotAcceptTheToken() throws Exception {
        Response response = post("/v1/auth/login", null, Map.of("provider", "kakao", "token", "garbage"));
        assertError(response, 401, "UNAUTHORIZED");
    }

    @Test
    void loginRejectsUnknownProvider() throws Exception {
        Response response = post("/v1/auth/login", null, Map.of("provider", "google", "token", "valid:x"));
        assertError(response, 400, "VALIDATION");
    }

    @Test
    void protectedEndpointsRequireAValidAccessToken() throws Exception {
        assertError(get("/v1/me", null), 401, "UNAUTHORIZED");
        assertError(get("/v1/me", "not-a-jwt"), 401, "UNAUTHORIZED");
        assertError(get("/v1/rooms", null), 401, "UNAUTHORIZED");
    }

    @Test
    void refreshRotatesTheRefreshToken() throws Exception {
        Session session = login("kakao", uniqueProviderUserId());

        Response refreshed = post("/v1/auth/refresh", null, Map.of("refreshToken", session.refreshToken()));
        assertThat(refreshed.status()).isEqualTo(200);
        String newAccessToken = refreshed.body().get("accessToken").asText();
        String newRefreshToken = refreshed.body().get("refreshToken").asText();
        assertThat(newRefreshToken).isNotEqualTo(session.refreshToken());
        assertThat(get("/v1/me", newAccessToken).status()).isEqualTo(200);

        // The old refresh token no longer works; the new one does.
        assertError(
                post("/v1/auth/refresh", null, Map.of("refreshToken", session.refreshToken())), 401, "UNAUTHORIZED");
        assertThat(post("/v1/auth/refresh", null, Map.of("refreshToken", newRefreshToken)).status())
                .isEqualTo(200);
    }

    @Test
    void profileUpdateValidatesInput() throws Exception {
        Session session = login("kakao", uniqueProviderUserId());

        Response updated = patch("/v1/me", session.accessToken(), Map.of("nickname", "  지수  ", "ageConfirmed", true));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("nickname").asText()).isEqualTo("지수");
        assertThat(updated.body().get("ageConfirmed").asBoolean()).isTrue();

        assertError(patch("/v1/me", session.accessToken(), Map.of("nickname", "   ")), 400, "VALIDATION");
        assertError(patch("/v1/me", session.accessToken(), Map.of("profileColor", "red")), 400, "VALIDATION");
        assertError(patch("/v1/me", session.accessToken(), Map.of("ageConfirmed", false)), 400, "VALIDATION");
    }

    @Test
    void withdrawErasesIdentitiesAndDevicesAndBlanksNickname() throws Exception {
        String providerUserId = uniqueProviderUserId();
        Session session = login("kakao", providerUserId);
        patch("/v1/me", session.accessToken(), Map.of("nickname", "민지", "ageConfirmed", true));
        String roomId = createRoom(session, "탈퇴 테스트");
        assertThat(post(
                                "/v1/devices",
                                session.accessToken(),
                                Map.of("platform", "ios", "pushToken", "dummy-push-" + UUID.randomUUID()))
                        .status())
                .isEqualTo(204);

        assertThat(call(HttpMethod.DELETE, "/v1/me", session.accessToken(), null).status())
                .isEqualTo(204);

        UUID userId = UUID.fromString(session.userId());
        assertThat(countIdentities(session.userId())).isZero();
        assertThat(count("SELECT count(*) FROM devices WHERE user_id = :id", userId)).isZero();
        assertThat(count("SELECT count(*) FROM refresh_tokens WHERE user_id = :id", userId)).isZero();
        assertThat(count(
                        "SELECT count(*) FROM users WHERE id = :id AND status = 'deleted'"
                                + " AND nickname IS NULL AND deleted_at IS NOT NULL",
                        userId))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM room_members WHERE user_id = :id AND left_at IS NULL", userId))
                .isZero();
        assertThat(roomId).isNotBlank();

        // Old tokens stop working, and logging in again starts a brand-new account.
        assertError(get("/v1/me", session.accessToken()), 401, "UNAUTHORIZED");
        assertError(
                post("/v1/auth/refresh", null, Map.of("refreshToken", session.refreshToken())), 401, "UNAUTHORIZED");
        Session again = login("kakao", providerUserId);
        assertThat(again.isNewUser()).isTrue();
        assertThat(again.userId()).isNotEqualTo(session.userId());
    }

    private int countIdentities(String userId) {
        return count("SELECT count(*) FROM auth_identities WHERE user_id = :id", UUID.fromString(userId));
    }

    private int count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Integer.class).single();
    }
}
