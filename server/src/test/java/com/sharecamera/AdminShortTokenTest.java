package com.sharecamera;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A token under 32 characters leaves the operator API off, even for whoever knows it. */
class AdminShortTokenTest extends IntegrationTest {

    private static final String SHORT = "0123456789012345678901234567890";

    @DynamicPropertySource
    static void adminProperties(DynamicPropertyRegistry registry) {
        registry.add("app.admin.token", () -> SHORT);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 2);
    }

    @Test
    void theCorrectShortTokenIsNotFound() throws Exception {
        assertError(callWithAuthorization(HttpMethod.GET, "/admin/stats", "Bearer " + SHORT, null), 404, "NOT_FOUND");
    }
}
