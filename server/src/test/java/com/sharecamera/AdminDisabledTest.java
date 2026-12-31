package com.sharecamera;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Without ADMIN_TOKEN the operator API does not exist. */
class AdminDisabledTest extends IntegrationTest {

    @DynamicPropertySource
    static void adminProperties(DynamicPropertyRegistry registry) {
        registry.add("app.admin.token", () -> "");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 2);
    }

    @Test
    void everyAdminCallIsNotFound() throws Exception {
        for (String authorization : new String[] {null, "Bearer ", "Bearer anything", "Bearer null"}) {
            assertError(callWithAuthorization(HttpMethod.GET, "/admin/stats", authorization, null), 404, "NOT_FOUND");
        }
        assertError(callWithAuthorization(HttpMethod.DELETE, "/admin/stats", null, null), 404, "NOT_FOUND");
    }
}
