package com.sharecamera.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sharecamera.config.AppProperties;
import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Kakao: POST {unlink-url} with "Authorization: KakaoAK {admin key}" and the form fields
 * target_id_type=user_id, target_id={kakao user id}.
 *
 * Apple: POST {token-url} (client_id, client_secret, code, grant_type=authorization_code)
 * returns refresh_token and id_token; POST {revoke-url} (client_id, client_secret, token,
 * token_type_hint=refresh_token) answers 200, also for a token revoked before. The client
 * secret is a short-lived ES256 JWT: header kid = key id; iss = team id, sub = client id,
 * aud = https://appleid.apple.com, iat, exp.
 *
 * Never logs keys, tokens, codes or provider user ids.
 */
@Component
public class RemoteProviderAccountClient implements ProviderAccountClient {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration CLIENT_SECRET_TTL = Duration.ofMinutes(5);
    /** Kakao's error code for "this user is not linked to the app". */
    private static final int KAKAO_NOT_LINKED = -101;

    private final AppProperties.Kakao kakao;
    private final AppProperties.Apple apple;
    private final ECPrivateKey applePrivateKey;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public RemoteProviderAccountClient(AppProperties properties, ObjectMapper objectMapper) {
        this.kakao = properties.auth().kakao();
        this.apple = properties.auth().apple();
        this.objectMapper = objectMapper;
        this.applePrivateKey = notBlank(apple.teamId()) && notBlank(apple.keyId()) && notBlank(apple.privateKey())
                ? parsePrivateKey(apple.privateKey())
                : null;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public boolean kakaoEnabled() {
        return notBlank(kakao.adminKey());
    }

    @Override
    public boolean appleEnabled() {
        return applePrivateKey != null;
    }

    @Override
    public AppleTokens exchangeAppleCode(String authorizationCode) {
        MultiValueMap<String, String> form = appleForm();
        form.add("code", authorizationCode);
        form.add("grant_type", "authorization_code");
        JsonNode body = restClient.post()
                .uri(apple.tokenUrl())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class);
        String refreshToken = body == null ? null : body.path("refresh_token").asText(null);
        String idToken = body == null ? null : body.path("id_token").asText(null);
        if (refreshToken == null || idToken == null) {
            throw new IllegalStateException("Apple token response without refresh_token or id_token");
        }
        try {
            // Received directly from Apple over TLS in answer to our authenticated request.
            return new AppleTokens(refreshToken, SignedJWT.parse(idToken).getJWTClaimsSet().getSubject());
        } catch (ParseException e) {
            throw new IllegalStateException("Apple token response with an unreadable id_token");
        }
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

    @Override
    public void revokeApple(String refreshToken) {
        MultiValueMap<String, String> form = appleForm();
        form.add("token", refreshToken);
        form.add("token_type_hint", "refresh_token");
        try {
            restClient.post()
                    .uri(apple.revokeUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            throw new IllegalStateException("Apple revoke failed with status " + e.getStatusCode().value());
        }
    }

    private MultiValueMap<String, String> appleForm() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", apple.clientId());
        form.add("client_secret", clientSecret(Instant.now()));
        return form;
    }

    private String clientSecret(Instant now) {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(apple.teamId())
                .subject(apple.clientId())
                .audience(apple.issuer())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(CLIENT_SECRET_TTL)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(apple.keyId()).build(), claims);
        try {
            jwt.sign(new ECDSASigner(applePrivateKey));
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign the Apple client secret");
        }
        return jwt.serialize();
    }

    private int kakaoErrorCode(RestClientResponseException e) {
        try {
            return objectMapper.readTree(e.getResponseBodyAsByteArray()).path("code").asInt(0);
        } catch (Exception parseFailure) {
            return 0;
        }
    }

    /**
     * Accepts the .p8 file's text as it arrives through an environment variable: with real
     * line breaks, with literal "\n", or as one line.
     */
    static ECPrivateKey parsePrivateKey(String pem) {
        String base64 = pem.replace("\\n", "")
                .replaceAll("-----[A-Z ]+-----", "")
                .replaceAll("\\s", "");
        try {
            byte[] der = Base64.getDecoder().decode(base64);
            return (ECPrivateKey) KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException | RuntimeException e) {
            // No cause attached: its message could quote key material.
            throw new IllegalStateException("app.auth.apple.private-key is not a PKCS#8 EC private key in PEM form");
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
