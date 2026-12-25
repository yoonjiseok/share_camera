package com.sharecamera.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.user.UserResponse;
import com.sharecamera.user.UserService;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {

    public record LoginResponse(
            String accessToken,
            String refreshToken,
            UserResponse user,
            // Explicit name: Jackson would otherwise treat the "is" accessor as property "newUser".
            @JsonProperty("isNewUser") boolean isNewUser) {}

    public record TokenPair(String accessToken, String refreshToken) {}

    private record ResolvedUser(UUID userId, boolean created) {}

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final SocialTokenVerifier verifier;
    private final ProviderAccountClient providerClient;
    private final TokenCipher cipher;
    private final TokenService tokenService;
    private final UserService userService;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Duration refreshTokenTtl;

    public AuthService(
            SocialTokenVerifier verifier,
            ProviderAccountClient providerClient,
            TokenCipher cipher,
            TokenService tokenService,
            UserService userService,
            JdbcClient jdbc,
            TransactionTemplate tx,
            AppProperties properties) {
        this.verifier = verifier;
        this.providerClient = providerClient;
        this.cipher = cipher;
        this.tokenService = tokenService;
        this.userService = userService;
        this.jdbc = jdbc;
        this.tx = tx;
        this.refreshTokenTtl = properties.auth().refreshTokenTtl();
    }

    public LoginResponse login(String providerValue, String token, String authorizationCode) {
        AuthProvider provider = AuthProvider.fromWire(providerValue);
        if (token == null || token.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "로그인 정보가 비어 있어요.");
        }
        // Network call to the provider happens outside the database transaction.
        String providerUserId = verifier.verify(provider, token);
        if (providerUserId == null || providerUserId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "로그인 정보를 확인할 수 없어요. 다시 로그인해 주세요.");
        }

        String appleRefreshTokenEnc = appleRefreshToken(provider, providerUserId, authorizationCode);

        return tx.execute(status -> {
            ResolvedUser resolved = findOrCreateUser(provider, providerUserId);
            if (appleRefreshTokenEnc != null) {
                jdbc.sql("""
                                UPDATE auth_identities SET apple_refresh_token_enc = :token
                                 WHERE provider = :provider AND provider_user_id = :providerUserId
                                """)
                        .param("token", appleRefreshTokenEnc)
                        .param("provider", provider.wire())
                        .param("providerUserId", providerUserId)
                        .update();
            }
            TokenPair tokens = issueTokens(resolved.userId());
            return new LoginResponse(
                    tokens.accessToken(),
                    tokens.refreshToken(),
                    userService.get(resolved.userId()),
                    resolved.created());
        });
    }

    /**
     * Apple requires the app's tokens to be revoked when the account is deleted, which needs a
     * refresh token. It is obtained here from the login's authorization code and returned
     * encrypted. Optional by design: without the code, without the Apple keys, or when
     * Apple cannot be reached, the login goes on and null is returned.
     */
    private String appleRefreshToken(AuthProvider provider, String providerUserId, String authorizationCode) {
        if (provider != AuthProvider.APPLE
                || authorizationCode == null
                || authorizationCode.isBlank()
                || !providerClient.appleEnabled()
                || !cipher.enabled()) {
            return null;
        }
        try {
            ProviderAccountClient.AppleTokens tokens = providerClient.exchangeAppleCode(authorizationCode);
            // The code must belong to the account that is logging in.
            if (!providerUserId.equals(tokens.subject())) {
                log.warn("Apple authorization code belongs to another account than the identity token; ignored");
                return null;
            }
            return cipher.encrypt(tokens.refreshToken());
        } catch (RuntimeException e) {
            // Type only: the message could contain the code or a token.
            log.warn("Apple authorization code exchange failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Rotation: the presented refresh token is revoked and a new pair is issued. */
    public TokenPair refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "로그인 정보가 비어 있어요.");
        }
        String hash = tokenService.hashRefreshToken(refreshToken);

        return tx.execute(status -> {
            Instant now = Db.now();
            // Single statement so the same refresh token cannot be used twice concurrently.
            Optional<UUID> userId = jdbc.sql("""
                            UPDATE refresh_tokens
                               SET revoked_at = :now
                             WHERE token_hash = :hash
                               AND revoked_at IS NULL
                               AND expires_at > :now
                            RETURNING user_id
                            """)
                    .param("now", Db.ts(now))
                    .param("hash", hash)
                    .query((rs, n) -> Db.uuid(rs, "user_id"))
                    .optional();
            if (userId.isEmpty() || !userService.isActive(userId.get())) {
                throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
            }
            return issueTokens(userId.get());
        });
    }

    private ResolvedUser findOrCreateUser(AuthProvider provider, String providerUserId) {
        Optional<UUID> existing = findUserId(provider, providerUserId);
        if (existing.isPresent()) {
            return new ResolvedUser(existing.get(), false);
        }

        Instant now = Db.now();
        UUID userId = UuidV7.generate();
        jdbc.sql("INSERT INTO users (id, status, created_at) VALUES (:id, 'active', :now)")
                .param("id", userId)
                .param("now", Db.ts(now))
                .update();
        // ON CONFLICT covers two first logins of the same account racing each other.
        int inserted = jdbc.sql("""
                        INSERT INTO auth_identities (id, user_id, provider, provider_user_id, created_at)
                        VALUES (:id, :userId, :provider, :providerUserId, :now)
                        ON CONFLICT (provider, provider_user_id) DO NOTHING
                        """)
                .param("id", UuidV7.generate())
                .param("userId", userId)
                .param("provider", provider.wire())
                .param("providerUserId", providerUserId)
                .param("now", Db.ts(now))
                .update();
        if (inserted == 1) {
            return new ResolvedUser(userId, true);
        }
        // Lost the race: drop the user row just created and use the winner's.
        jdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId).update();
        UUID winner = findUserId(provider, providerUserId)
                .orElseThrow(() -> new IllegalStateException("auth identity vanished during login"));
        return new ResolvedUser(winner, false);
    }

    private Optional<UUID> findUserId(AuthProvider provider, String providerUserId) {
        return jdbc.sql("""
                        SELECT user_id FROM auth_identities
                         WHERE provider = :provider AND provider_user_id = :providerUserId
                        """)
                .param("provider", provider.wire())
                .param("providerUserId", providerUserId)
                .query((rs, n) -> Db.uuid(rs, "user_id"))
                .optional();
    }

    private TokenPair issueTokens(UUID userId) {
        Instant now = Db.now();
        String refreshToken = tokenService.newRefreshToken();
        jdbc.sql("""
                        INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, created_at)
                        VALUES (:id, :userId, :hash, :expiresAt, :now)
                        """)
                .param("id", UuidV7.generate())
                .param("userId", userId)
                .param("hash", tokenService.hashRefreshToken(refreshToken))
                .param("expiresAt", Db.ts(now.plus(refreshTokenTtl)))
                .param("now", Db.ts(now))
                .update();
        return new TokenPair(tokenService.issueAccessToken(userId), refreshToken);
    }
}
