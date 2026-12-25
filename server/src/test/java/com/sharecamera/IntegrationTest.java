package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.auth.AuthProvider;
import com.sharecamera.auth.SocialTokenVerifier;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Full application against a real PostgreSQL (Testcontainers), so partial unique
 * indexes and CHECK constraints behave as in production. Only the provider token
 * check is stubbed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(IntegrationTest.FakeVerifierConfig.class)
public abstract class IntegrationTest {

    /** One container shared by all test classes; stopped by Testcontainers when the JVM exits. */
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // Dummy values for tests only.
        registry.add("app.auth.jwt-secret", () -> "test-only-dummy-secret-test-only-dummy-secret");
        registry.add("app.auth.kakao.app-id", () -> "0");
        registry.add("app.auth.apple.client-id", () -> "com.sharecamera.app.test");
        registry.add("app.invite.base-url", () -> "https://invite.test");
        registry.add("app.scheduling.enabled", () -> "false");
    }

    /** Accepts tokens of the form "valid:{providerUserId}" and rejects everything else. */
    @TestConfiguration
    static class FakeVerifierConfig {
        @Bean
        @Primary
        SocialTokenVerifier fakeSocialTokenVerifier() {
            return (AuthProvider provider, String token) -> {
                if (token.startsWith("valid:")) {
                    return token.substring("valid:".length());
                }
                throw new ApiException(ErrorCode.UNAUTHORIZED, "invalid test token");
            };
        }
    }

    protected record Session(String accessToken, String refreshToken, String userId, boolean isNewUser) {}

    protected record Response(int status, JsonNode body) {}

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcClient jdbc;

    protected Response call(HttpMethod method, String path, String accessToken, Object body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, path);
        if (accessToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        return new Response(response.getStatus(), content.isEmpty() ? null : objectMapper.readTree(content));
    }

    protected Response get(String path, String accessToken) throws Exception {
        return call(HttpMethod.GET, path, accessToken, null);
    }

    protected Response post(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.POST, path, accessToken, body);
    }

    protected Response patch(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.PATCH, path, accessToken, body);
    }

    protected static void assertError(Response response, int status, String code) {
        assertThat(response.status()).isEqualTo(status);
        assertThat(response.body().get("code").asText()).isEqualTo(code);
        assertThat(response.body().get("message").asText()).isNotBlank();
    }

    protected static String uniqueProviderUserId() {
        return "test-" + UUID.randomUUID();
    }

    /** Logs in through the real endpoint with the stubbed provider check. */
    protected Session login(String provider, String providerUserId) throws Exception {
        Response response =
                post("/v1/auth/login", null, Map.of("provider", provider, "token", "valid:" + providerUserId));
        assertThat(response.status()).isEqualTo(200);
        JsonNode body = response.body();
        return new Session(
                body.get("accessToken").asText(),
                body.get("refreshToken").asText(),
                body.get("user").get("id").asText(),
                body.get("isNewUser").asBoolean());
    }

    /** A fresh user who has a nickname and has confirmed their age. */
    protected Session newUser(String nickname) throws Exception {
        Session session = login("kakao", uniqueProviderUserId());
        Response response = patch(
                "/v1/me",
                session.accessToken(),
                Map.of("nickname", nickname, "profileColor", "#FF8800", "ageConfirmed", true));
        assertThat(response.status()).isEqualTo(200);
        return session;
    }

    protected String createRoom(Session owner, String name) throws Exception {
        Response response = post("/v1/rooms", owner.accessToken(), Map.of("name", name));
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("id").asText();
    }

    protected String createInvite(Session member, String roomId) throws Exception {
        Response response = post("/v1/rooms/" + roomId + "/invites", member.accessToken(), null);
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("code").asText();
    }

    protected void join(Session user, String roomId, Session existingMember) throws Exception {
        String code = createInvite(existingMember, roomId);
        assertThat(post("/v1/invites/" + code + "/accept", user.accessToken(), null).status())
                .isEqualTo(200);
    }
}
