package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
 * login and the dev plan switches exist. Uses the same containers as the other tests.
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
    void devLoginAndPlanSwitchesWorkWithTheLocalProfile() throws Exception {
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
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("plan").asText()).isEqualTo("free");

        JsonNode on = call("POST", "/v1/dev/rooms/" + roomId + "/subscription", token, null);

        assertThat(on.get("plan").asText()).isEqualTo("subscription");
        assertThat(on.get("maxMembers").asInt()).isEqualTo(30);
        assertThat(on.get("subscription").get("paidByMe").asBoolean()).isTrue();

        JsonNode off = call("POST", "/v1/dev/rooms/" + roomId + "/subscription/expire", token, null);

        assertThat(off.get("plan").asText()).isEqualTo("free");
        assertThat(off.get("coverageEndedAt").isNull()).isFalse();

        LocalDate today = LocalDate.now(IntegrationTest.TestClock.SEOUL);
        JsonNode prepaid = call(
                "POST",
                "/v1/dev/rooms/" + roomId + "/prepaid",
                token,
                Map.of("tier", "medium", "eventDate", today.plusDays(10).toString()));
        assertThat(prepaid.get("plan").asText()).isEqualTo("prepaid");
        assertThat(prepaid.get("maxMembers").asInt()).isEqualTo(150);
        // The dev switches record what a real payment would, at the configured price.
        assertThat(prepaid.get("payment").get("amount").asInt()).isEqualTo(9900);
        assertThat(prepaid.get("payment").get("refundable").asBoolean()).isTrue();
        String prepaidPayment = prepaid.get("payment").get("paymentId").asText();
        JsonNode moved = call(
                "PUT",
                "/v1/dev/rooms/" + roomId + "/prepaid/event-date",
                token,
                Map.of("eventDate", today.minusDays(40).toString()));
        assertThat(moved.get("prepaid").get("eventDate").asText()).isEqualTo(today.minusDays(40).toString());

        JsonNode refunded = call("POST", "/v1/dev/payments/" + prepaidPayment + "/refund", token, null);
        assertThat(refunded.get("status").asText()).isEqualTo("refunded");
        assertThat(call("GET", "/v1/rooms/" + roomId, token, null).get("plan").asText()).isEqualTo("free");

        // Subscribe again and pay one more period.
        JsonNode first = call("POST", "/v1/dev/rooms/" + roomId + "/subscription", token, null);
        JsonNode renewed = call("POST", "/v1/dev/rooms/" + roomId + "/subscription/renew", token, null);
        assertThat(java.time.Instant.parse(renewed.get("subscription").get("currentPeriodEnd").asText()))
                .isEqualTo(java.time.Instant.parse(first.get("subscription").get("currentPeriodEnd").asText())
                        .plus(java.time.Duration.ofDays(30)));
        assertThat(renewed.get("payment").get("paymentId").asText())
                .isNotEqualTo(first.get("payment").get("paymentId").asText());
        assertThat(call("GET", "/v1/me/payments", token, null).get("payments")).hasSize(4);

        // A participant without login joins the dev user's room.
        String freeRoom = call("POST", "/v1/rooms", token, Map.of("name", "하객 방")).get("id").asText();
        String code = call("POST", "/v1/rooms/" + freeRoom + "/invites", token, null).get("code").asText();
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

        // The dev switches still need a login.
        MockHttpServletResponse anonymous = mockMvc.perform(
                        MockMvcRequestBuilders.post("/v1/dev/rooms/" + roomId + "/subscription"))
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
