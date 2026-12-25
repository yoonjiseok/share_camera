package com.sharecamera.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Issues and checks the server's own access JWT (HS256) and creates opaque refresh tokens. */
@Component
public class TokenService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JWSSigner signer;
    private final JWSVerifier verifier;
    private final Duration accessTokenTtl;

    public TokenService(AppProperties properties) {
        byte[] secret = properties.auth().jwtSecret().getBytes(StandardCharsets.UTF_8);
        try {
            // HS256 needs a secret of at least 32 bytes; the library rejects shorter ones.
            this.signer = new MACSigner(secret);
            this.verifier = new MACVerifier(secret);
        } catch (JOSEException e) {
            throw new IllegalStateException("app.auth.jwt-secret must be at least 32 bytes", e);
        }
        this.accessTokenTtl = properties.auth().accessTokenTtl();
    }

    public String issueAccessToken(UUID userId) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(accessTokenTtl)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign access token", e);
        }
        return jwt.serialize();
    }

    /** @return the user id in the token; throws UNAUTHORIZED when the token is invalid or expired. */
    public UUID parseAccessToken(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                throw unauthorized();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expiresAt = claims.getExpirationTime();
            String subject = claims.getSubject();
            if (expiresAt == null || subject == null || !expiresAt.after(new Date())) {
                throw unauthorized();
            }
            return UUID.fromString(subject);
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            throw unauthorized();
        }
    }

    public String newRefreshToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Only this hash is stored; the refresh token itself never reaches the database. */
    public String hashRefreshToken(String refreshToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(refreshToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException unauthorized() {
        return new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
    }
}
