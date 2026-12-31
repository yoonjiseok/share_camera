package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.http.MediaType;

@TestPropertySource(properties = {
    "app.rate-limit.guest-join.max=2",
    "app.rate-limit.upload-start.max=2",
    "app.rate-limit.report.max=2",
    "app.rate-limit.upload-complete.max=3",
    "app.rate-limit.kakao-login.max=5",
    "app.rate-limit.logout-others.max=2"
})
class RateLimitTest extends IntegrationTest {

    @Test
    void guestJoinIsLimitedPerClientAddressAndOpensAgainInTheNextWindow() throws Exception {
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "우리 방"));

        assertThat(joinFrom("10.0.0.1", null, code)).isEqualTo(200);
        assertThat(joinFrom("10.0.0.1", null, code)).isEqualTo(200);
        assertThat(joinFrom("10.0.0.1", null, code)).isEqualTo(429);
        // A forwarded header is not believed unless a proxy is declared to be in front.
        assertThat(joinFrom("10.0.0.1", "203.0.113.9", code)).isEqualTo(429);
        assertThat(joinFrom("10.0.0.2", null, code)).isEqualTo(200);

        clock.set(clock.instant().plus(Duration.ofMinutes(11)));
        assertThat(joinFrom("10.0.0.1", null, code)).isEqualTo(200);
    }

    @Test
    void uploadStartAndReportAreLimitedPerUser() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session friend = newUser("친구");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);

        String photo = uploadPhoto(owner, gatheringId).get("id").asText();
        assertThat(startUpload(owner, gatheringId, newHash(), "camera").status()).isEqualTo(200);
        assertError(startUpload(owner, gatheringId, newHash(), "camera"), 429, "RATE_LIMITED");
        assertThat(startUpload(friend, gatheringId, newHash(), "camera").status()).isEqualTo(200);

        Map<String, Object> report = Map.of("photoId", photo, "reason", "test");
        assertThat(post("/v1/reports", friend.accessToken(), report).status()).isEqualTo(204);
        assertThat(post("/v1/reports", friend.accessToken(), report).status()).isEqualTo(204);
        assertError(post("/v1/reports", friend.accessToken(), report), 429, "RATE_LIMITED");
    }

    @Test
    void completionIsLimitedPerUser() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        Session friend = newUser("친구");
        join(friend, roomId, owner);
        String gatheringId = startGathering(owner, roomId);

        String photo = uploadPhoto(owner, gatheringId).get("id").asText();
        String path = "/v1/photos/" + photo + "/complete";
        assertThat(post(path, owner.accessToken(), null).status()).isEqualTo(200);
        assertThat(post(path, owner.accessToken(), null).status()).isEqualTo(200);
        assertError(post(path, owner.accessToken(), null), 429, "RATE_LIMITED");
        uploadPhoto(friend, gatheringId);

        clock.set(clock.instant().plus(Duration.ofMinutes(11)));
        assertThat(post(path, owner.accessToken(), null).status()).isEqualTo(200);
    }

    @Test
    void logoutOthersIsLimitedPerUser() throws Exception {
        Session mine = login(uniqueProviderUserId());
        Session other = login(uniqueProviderUserId());

        assertThat(logoutOthers(mine)).isEqualTo(204);
        assertThat(logoutOthers(mine)).isEqualTo(204);
        assertThat(logoutOthers(mine)).isEqualTo(429);
        assertThat(logoutOthers(other)).isEqualTo(204);
    }

    private int logoutOthers(Session user) throws Exception {
        return exchange(
                        HttpMethod.POST,
                        "/v1/auth/logout-others",
                        null,
                        Map.of("Authorization", "Bearer " + user.accessToken(), "X-Requested-With", "x"),
                        user.refreshToken())
                .getStatus();
    }

    private int joins;

    private int joinFrom(String address, String forwardedFor, String code) throws Exception {
        var request = MockMvcRequestBuilders.request(HttpMethod.POST, "/v1/invites/" + code + "/join")
                .contentType(MediaType.APPLICATION_JSON)
                // A new name each time: one room cannot hold two of the same.
                .content("{\"nickname\":\"g" + joins++ + "\",\"profileColor\":\"#000000\",\"ageConfirmed\":true}")
                .with(servletRequest -> {
                    servletRequest.setRemoteAddr(address);
                    return servletRequest;
                });
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        return response.getStatus();
    }
}
