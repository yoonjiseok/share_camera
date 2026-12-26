package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

/** Credentials are allowed across origins only for the configured ones. */
@TestPropertySource(properties = "app.cors.allowed-origins=https://web.test")
class CorsTest extends IntegrationTest {

    @Test
    void onlyConfiguredOriginsMayCallWithCredentials() throws Exception {
        MockHttpServletResponse allowed = preflight("https://web.test");
        assertThat(allowed.getStatus()).isEqualTo(200);
        assertThat(allowed.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://web.test");
        assertThat(allowed.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");

        MockHttpServletResponse refused = preflight("https://evil.test");
        assertThat(refused.getStatus()).isEqualTo(403);
        assertThat(refused.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    private MockHttpServletResponse preflight(String origin) throws Exception {
        return exchange(
                HttpMethod.OPTIONS,
                "/v1/auth/refresh",
                null,
                Map.of(
                        "Origin", origin,
                        "Access-Control-Request-Method", "POST",
                        "Access-Control-Request-Headers", "x-requested-with"),
                null);
    }
}
