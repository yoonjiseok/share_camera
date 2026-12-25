package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.auth.SocialTokenVerifier;
import com.sharecamera.local.LocalDevConfig;
import com.sharecamera.local.LocalDevController;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/** Without the "local" Spring profile none of the local preview helpers exist. */
class ProfileTest extends IntegrationTest {

    @Autowired
    ApplicationContext context;

    @Test
    void devEndpointAndDevLoginAreAbsentInTheDefaultProfile() throws Exception {
        assertThat(context.getEnvironment().getActiveProfiles()).doesNotContain("local");
        assertThat(context.getBeanNamesForType(LocalDevController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(LocalDevConfig.class)).isEmpty();
        assertThat(context.getBeansOfType(SocialTokenVerifier.class)).doesNotContainKey("devSocialTokenVerifier");

        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        assertError(
                post("/v1/dev/rooms/" + roomId + "/subscription", owner.accessToken(), Map.of("active", true)),
                404,
                "NOT_FOUND");
        assertThat(subscriptionStatus(roomId)).isNull();
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("subscribed").asBoolean()).isFalse();
        // A "dev:" token is just an invalid token.
        assertError(post("/v1/auth/login", null, Map.of("provider", "kakao", "token", "dev:someone")), 401, "UNAUTHORIZED");
    }
}
