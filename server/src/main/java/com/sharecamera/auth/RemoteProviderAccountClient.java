package com.sharecamera.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * POST {unlink-url} with "Authorization: KakaoAK {admin key}" and the form fields
 * target_id_type=user_id, target_id={kakao user id}. Never logs keys or Kakao user ids.
 */
@Component
public class RemoteProviderAccountClient implements ProviderAccountClient {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    /** Kakao's error code for "this user is not linked to the app". */
    private static final int KAKAO_NOT_LINKED = -101;

    private final AppProperties.Kakao kakao;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public RemoteProviderAccountClient(AppProperties properties, ObjectMapper objectMapper) {
        this.kakao = properties.auth().kakao();
        this.objectMapper = objectMapper;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public boolean kakaoEnabled() {
        return kakao.adminKey() != null && !kakao.adminKey().isBlank();
    }

    @Override
    public void unlinkKakao(String kakaoUserId) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("target_id_type", "user_id");
        form.add("target_id", kakaoUserId);
        try {
            restClient.post()
                    .uri(kakao.unlinkUrl())
                    .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + kakao.adminKey())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 400 && kakaoErrorCode(e) == KAKAO_NOT_LINKED) {
                // Already unlinked (by the user in Kakao, or by an earlier attempt): nothing left to do.
                return;
            }
            // Status only: the response body could repeat the user id.
            throw new IllegalStateException("Kakao unlink failed with status " + e.getStatusCode().value());
        }
    }

    private int kakaoErrorCode(RestClientResponseException e) {
        try {
            return objectMapper.readTree(e.getResponseBodyAsByteArray()).path("code").asInt(0);
        } catch (Exception parseFailure) {
            return 0;
        }
    }
}
