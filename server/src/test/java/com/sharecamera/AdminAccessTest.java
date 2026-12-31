package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Who gets at the operator API: only the bearer of its token, from the machine itself. */
@ExtendWith(OutputCaptureExtension.class)
class AdminAccessTest extends AdminSupport {

    private void assertHidden(HttpMethod method, String path, String authorization) throws Exception {
        assertError(callWithAuthorization(method, path, authorization, null), 404, "NOT_FOUND");
    }

    @Test
    void theCorrectTokenWorks() throws Exception {
        Response response = adminGet("/admin/stats");

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body().has("rooms")).isTrue();
    }

    @Test
    void anythingElseIsNotFound() throws Exception {
        Session user = newUser("참여자");
        for (String authorization : new String[] {
            null, "Bearer wrong", "Bearer " + TOKEN + "x", "Bearer " + TOKEN.substring(1), TOKEN, "Basic " + TOKEN,
            "Bearer " + user.accessToken()
        }) {
            assertHidden(HttpMethod.GET, "/admin/stats", authorization);
        }
        // Neither a wrong method nor an unknown path nor another spelling says that it is there.
        assertHidden(HttpMethod.DELETE, "/admin/stats", null);
        assertHidden(HttpMethod.GET, "/admin/nothing", null);
        assertHidden(HttpMethod.GET, "/admin", null);
        assertHidden(HttpMethod.GET, "/%61dmin/stats", null);
        assertHidden(HttpMethod.GET, "/admin;x=1/stats", null);
    }

    @Test
    void theAdminTokenIsNoParticipantSession() throws Exception {
        assertError(callWithAuthorization(HttpMethod.GET, "/v1/me", "Bearer " + TOKEN, null), 401, "UNAUTHORIZED");
    }

    @Test
    void aRequestThatCameThroughAProxyIsNotFound() throws Exception {
        int status = mockMvc.perform(MockMvcRequestBuilders.get(URI.create("/admin/stats"))
                        .header("Authorization", "Bearer " + TOKEN)
                        .header("X-Forwarded-For", "203.0.113.5"))
                .andReturn()
                .getResponse()
                .getStatus();

        assertThat(status).isEqualTo(404);
    }

    @Test
    void tooManyFailuresShutTheDoorForAWhile() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertHidden(HttpMethod.GET, "/admin/stats", "Bearer wrong");
        }
        assertHidden(HttpMethod.GET, "/admin/stats", "Bearer " + TOKEN);

        clock.set(clock.instant().plus(Duration.ofMinutes(11)));

        assertThat(adminGet("/admin/stats").status()).isEqualTo(200);
    }

    @Test
    void successfulCallsAreNotLimited() throws Exception {
        for (int i = 0; i < 30; i++) {
            assertThat(adminGet("/admin/stats").status()).isEqualTo(200);
        }
    }

    @Test
    void theRequestLogNamesTheRouteOnlyAndNeverTheToken(CapturedOutput output) throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        exchange(
                HttpMethod.GET,
                "/admin/rooms/" + roomId,
                null,
                Map.of("Authorization", "Bearer " + TOKEN, "X-Request-Id", "adm-1"),
                null);
        adminGet("/admin/rooms?query=SECRETQUERY");

        assertThat(output.getOut()).contains("GET /admin/rooms/{roomId} 200", "GET /admin/rooms 200");
        assertThat(output.getAll()).doesNotContain(TOKEN, "SECRETQUERY", "/admin/rooms/" + roomId);
    }
}
