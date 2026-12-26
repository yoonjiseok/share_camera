package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.auth.KakaoLoginClient;
import com.sharecamera.local.LocalDevConfig;
import com.sharecamera.local.LocalDevController;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;

/** Without the "local" Spring profile none of the local preview helpers exist. */
class ProfileTest extends IntegrationTest {

    @Autowired
    ApplicationContext context;

    @Test
    void devEndpointAndDevLoginAreAbsentInTheDefaultProfile() throws Exception {
        assertThat(context.getEnvironment().getActiveProfiles()).doesNotContain("local");
        assertThat(context.getBeanNamesForType(LocalDevController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(LocalDevConfig.class)).isEmpty();
        assertThat(context.getBeansOfType(KakaoLoginClient.class)).doesNotContainKey("devKakaoLoginClient");

        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        assertError(post("/v1/dev/me/subscription", owner.accessToken(), Map.of("active", true)), 404, "NOT_FOUND");
        assertThat(subscriptionStatus(owner)).isNull();
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isFalse();
        // A "dev:" code is just an invalid code.
        assertError(
                post("/v1/auth/kakao", null, Map.of("code", "dev:someone", "redirectUri", REDIRECT_URI)),
                401,
                "UNAUTHORIZED");
        // Outside the local profile the refresh cookie is Secure.
        assertThat(exchange(
                                HttpMethod.POST,
                                "/v1/auth/kakao",
                                Map.of("code", "valid:" + uniqueProviderUserId(), "redirectUri", REDIRECT_URI),
                                Map.of(),
                                null)
                        .getCookie(REFRESH_COOKIE)
                        .getSecure())
                .isTrue();
    }
}
