package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;

/** Behind our own reverse proxy the client is the last forwarded address, the one the proxy added. */
@TestPropertySource(properties = {"app.rate-limit.trusted-proxy=true", "app.rate-limit.recovery.max=1"})
class TrustedProxyTest extends IntegrationTest {

    private String code;

    @Test
    void theAddressTheProxyAppendedIsTheClient() throws Exception {
        Session owner = newUser("방장");
        code = createInvite(owner, createRoom(owner, "우리 방"));

        assertThat(redeemVia("203.0.113.1")).isEqualTo(401);
        assertThat(redeemVia("203.0.113.1")).isEqualTo(429);
        // What the client wrote itself (left of the proxy's entry) changes nothing.
        assertThat(redeemVia("198.51.100.7, 203.0.113.1")).isEqualTo(429);
        assertThat(redeemVia("203.0.113.2")).isEqualTo(401);
    }

    private int redeemVia(String forwardedFor) throws Exception {
        return exchange(
                        HttpMethod.POST,
                        "/v1/invites/" + code + "/recover",
                        Map.of("userId", UUID.randomUUID().toString(), "pin", "000000"),
                        Map.of("X-Forwarded-For", forwardedFor),
                        null)
                .getStatus();
    }
}
