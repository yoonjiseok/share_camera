package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;

/** Behind our own reverse proxy the client is the last forwarded address, the one the proxy added. */
@TestPropertySource(properties = {"app.rate-limit.trusted-proxy=true", "app.rate-limit.kakao-login.max=1"})
class TrustedProxyTest extends IntegrationTest {

    @Test
    void theAddressTheProxyAppendedIsTheClient() throws Exception {
        assertThat(redeemVia("203.0.113.1")).isEqualTo(401);
        assertThat(redeemVia("203.0.113.1")).isEqualTo(429);
        // What the client wrote itself (left of the proxy's entry) changes nothing.
        assertThat(redeemVia("198.51.100.7, 203.0.113.1")).isEqualTo(429);
        assertThat(redeemVia("203.0.113.2")).isEqualTo(401);
    }

    private int redeemVia(String forwardedFor) throws Exception {
        return exchange(
                        HttpMethod.POST,
                        "/v1/auth/kakao",
                        Map.of("code", "bad", "redirectUri", REDIRECT_URI),
                        Map.of("X-Forwarded-For", forwardedFor),
                        null)
                .getStatus();
    }
}
