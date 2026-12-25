package com.sharecamera.auth;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Kakao: asks Kakao's token-info API who the access token belongs to and which app issued it.
 * Apple: verifies the identity token's signature against Apple's JWKS, plus issuer, audience and expiry.
 *
 * Never logs tokens or provider user ids.
 */
@Component
public class RemoteSocialTokenVerifier implements SocialTokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(RemoteSocialTokenVerifier.class);
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final AppProperties.Kakao kakao;
    private final RestClient restClient;
    private final DefaultJWTProcessor<SecurityContext> appleProcessor;

    public RemoteSocialTokenVerifier(AppProperties properties) {
        this.kakao = properties.auth().kakao();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();

        AppProperties.Apple apple = properties.auth().apple();
        JWKSource<SecurityContext> appleKeys;
        try {
            // Keys are fetched lazily on first use and cached by the library.
            appleKeys = JWKSourceBuilder.create(URI.create(apple.jwksUrl()).toURL()).build();
        } catch (MalformedURLException e) {
            throw new IllegalStateException("app.auth.apple.jwks-url is not a valid URL", e);
        }
        this.appleProcessor = new DefaultJWTProcessor<>();
        this.appleProcessor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, appleKeys));
        this.appleProcessor.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(
                apple.clientId(),
                new JWTClaimsSet.Builder().issuer(apple.issuer()).build(),
                Set.of("sub", "exp", "iat")));
    }

    @Override
    public String verify(AuthProvider provider, String token) {
        return switch (provider) {
            case KAKAO -> verifyKakao(token);
            case APPLE -> verifyApple(token);
        };
    }

    private String verifyKakao(String accessToken) {
        KakaoTokenInfo info;
        try {
            info = restClient.get()
                    .uri(kakao.tokenInfoUrl())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .retrieve()
                    .body(KakaoTokenInfo.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw invalidLogin();
            }
            log.warn("Kakao token check failed with status {}", e.getStatusCode().value());
            throw providerUnavailable();
        } catch (RuntimeException e) {
            log.warn("Kakao token check failed: {}", e.getClass().getSimpleName());
            throw providerUnavailable();
        }
        // The token must have been issued for our Kakao app, not some other app.
        if (info == null || info.id() == null || info.appId() == null
                || !kakao.appId().equals(String.valueOf(info.appId()))) {
            throw invalidLogin();
        }
        return String.valueOf(info.id());
    }

    private String verifyApple(String identityToken) {
        try {
            JWTClaimsSet claims = appleProcessor.process(identityToken, null);
            return claims.getSubject();
        } catch (com.nimbusds.jose.KeySourceException e) {
            log.warn("Apple key fetch failed: {}", e.getClass().getSimpleName());
            throw providerUnavailable();
        } catch (Exception e) {
            // Malformed token, bad signature, wrong issuer/audience, expired.
            throw invalidLogin();
        }
    }

    private static ApiException invalidLogin() {
        return new ApiException(ErrorCode.UNAUTHORIZED, "로그인 정보를 확인할 수 없어요. 다시 로그인해 주세요.");
    }

    private static ApiException providerUnavailable() {
        return new ApiException(ErrorCode.INTERNAL, "로그인 서버에 연결할 수 없어요. 잠시 후 다시 시도해 주세요.");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record KakaoTokenInfo(@JsonProperty("id") Long id, @JsonProperty("app_id") Long appId) {}
}
