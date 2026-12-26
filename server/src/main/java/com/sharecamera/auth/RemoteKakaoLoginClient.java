package com.sharecamera.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * POSTs the code to Kakao's token endpoint with our REST API key (and client secret, when the
 * Kakao app has one), then asks the token-info endpoint whose access token that is. The Kakao
 * tokens are not kept.
 *
 * Never logs codes, tokens, the client secret or Kakao user ids.
 */
@Component
public class RemoteKakaoLoginClient implements KakaoLoginClient {

    private static final Logger log = LoggerFactory.getLogger(RemoteKakaoLoginClient.class);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final AppProperties.Kakao kakao;
    private final RestClient restClient;

    public RemoteKakaoLoginClient(AppProperties properties) {
        this.kakao = properties.auth().kakao();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public String kakaoUserId(String code, String redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("client_id", kakao.clientId());
        form.add("redirect_uri", redirectUri);
        form.add("code", code);
        if (kakao.clientSecret() != null && !kakao.clientSecret().isBlank()) {
            form.add("client_secret", kakao.clientSecret());
        }
        try {
            KakaoToken token = restClient.post()
                    .uri(kakao.tokenUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(KakaoToken.class);
            if (token == null || token.accessToken() == null) {
                throw invalidLogin();
            }
            KakaoTokenInfo info = restClient.get()
                    .uri(kakao.tokenInfoUrl())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token.accessToken())
                    .retrieve()
                    .body(KakaoTokenInfo.class);
            if (info == null || info.id() == null) {
                throw invalidLogin();
            }
            return String.valueOf(info.id());
        } catch (ApiException e) {
            throw e;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw invalidLogin();
            }
            log.warn("Kakao login failed with status {}", e.getStatusCode().value());
            throw providerUnavailable();
        } catch (RuntimeException e) {
            log.warn("Kakao login failed: {}", e.getClass().getSimpleName());
            throw providerUnavailable();
        }
    }

    private static ApiException invalidLogin() {
        return new ApiException(ErrorCode.UNAUTHORIZED, "카카오 로그인 정보를 확인할 수 없어요. 다시 로그인해 주세요.");
    }

    private static ApiException providerUnavailable() {
        return new ApiException(ErrorCode.INTERNAL, "로그인 서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KakaoToken(@JsonProperty("access_token") String accessToken) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KakaoTokenInfo(@JsonProperty("id") Long id) {}
}
