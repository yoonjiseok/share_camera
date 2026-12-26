package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The application as started for the local browser preview (Spring profile "local"): dev
 * login and the dev subscription switch exist. Uses the same containers as the other tests.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class LocalProfileTest {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IntegrationTest.registerProperties(registry);
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ObjectMapper objectMapper;

    @Test
    void devLoginAndSubscriptionSwitchWorkWithTheLocalProfile() throws Exception {
        MockHttpServletResponse loginResponse = mockMvc.perform(
                        MockMvcRequestBuilders.post("/v1/auth/kakao")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"code\":\"dev:preview-user\",\"redirectUri\":\"http://localhost:8081/kakao\"}"))
                .andReturn()
                .getResponse();
        assertThat(loginResponse.getStatus()).isEqualTo(200);
        // Plain http on localhost: the cookie must not be Secure here.
        assertThat(loginResponse.getCookie("refresh_token").getSecure()).isFalse();
        String token = objectMapper.readTree(loginResponse.getContentAsString()).get("accessToken").asText();
        call("PATCH", "/v1/me", token, Map.of("nickname", "미리보기", "ageConfirmed", true));
        String roomId = call("POST", "/v1/rooms", token, Map.of("name", "미리보기 방")).get("id").asText();
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("subscribed").asBoolean()).isFalse();

        JsonNode on = call("POST", "/v1/dev/me/subscription", token, Map.of("active", true));

        // The answer is the caller's own subscription; their room is now a subscribed room.
        assertThat(on.get("status").asText()).isEqualTo("active");
        assertThat(on.get("currentPeriodEnd").isNull()).isFalse();
        assertThat(call("GET", "/v1/me/subscription", token, null).get("status").asText()).isEqualTo("active");
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("subscribed").asBoolean()).isTrue();

        JsonNode off = call("POST", "/v1/dev/me/subscription", token, Map.of("active", false));

        assertThat(off.get("status").asText()).isEqualTo("expired");
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("subscribed").asBoolean()).isFalse();
        assertThat(call("GET", "/v1/rooms/" + roomId + "/subscription", token, null).get("coverageEndedAt").isNull())
                .isFalse();

        // A participant without login joins the dev user's room.
        String code = call("POST", "/v1/rooms/" + roomId + "/invites", token, null).get("code").asText();
        JsonNode guest = call(
                "POST",
                "/v1/invites/" + code + "/join",
                null,
                Map.of("nickname", "하객", "profileColor", "#000000", "ageConfirmed", true));
        assertThat(guest.get("user").get("kakaoLinked").asBoolean()).isFalse();

        MockHttpServletResponse preflight = mockMvc.perform(
                        MockMvcRequestBuilders.options("/v1/auth/refresh")
                                .header("Origin", "http://localhost:8081")
                                .header("Access-Control-Request-Method", "POST"))
                .andReturn()
                .getResponse();
        assertThat(preflight.getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");

        // And on again.
        assertThat(call("POST", "/v1/dev/me/subscription", token, Map.of("active", true)).get("status").asText())
                .isEqualTo("active");
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("subscribed").asBoolean()).isTrue();

        // The dev switch still needs a login.
        MockHttpServletResponse anonymous = mockMvc.perform(
                        MockMvcRequestBuilders.post("/v1/dev/me/subscription")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"active\":true}"))
                .andReturn()
                .getResponse();
        assertThat(anonymous.getStatus()).isEqualTo(401);
    }

    private JsonNode call(String method, String path, String accessToken, Object body) throws Exception {
        var request = MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method), path);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        if (accessToken != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }
}
