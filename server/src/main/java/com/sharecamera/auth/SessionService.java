package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Secrets;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A browser session: a short-lived access token for the response body and a long-lived refresh
 * token that only ever travels in a cookie (see {@link RefreshCookie}). Every use replaces the
 * refresh token with one that lives the full lifetime again.
 */
@Service
public class SessionService {

    public record Session(UUID userId, String accessToken, String refreshToken) {}

    private record Rotated(UUID userId, UUID sessionId) {}

    private final JdbcClient jdbc;
    private final TokenService tokenService;
    private final Duration refreshTokenTtl;
    private final Duration reuseGrace;

    public SessionService(JdbcClient jdbc, TokenService tokenService, AppProperties properties) {
        this.jdbc = jdbc;
        this.tokenService = tokenService;
        this.refreshTokenTtl = properties.auth().refreshTokenTtl();
        this.reuseGrace = properties.auth().refreshReuseGrace();
    }

    /** A session for one more browser. */
    @Transactional
    public Session issue(UUID userId) {
        return issue(userId, UuidV7.generate());
    }

    private Session issue(UUID userId, UUID sessionId) {
        Instant now = Db.now();
        String refreshToken = Secrets.generate();
        jdbc.sql("""
                        INSERT INTO refresh_tokens (id, user_id, session_id, token_hash, expires_at, created_at)
                        VALUES (:id, :userId, :sessionId, :hash, :expiresAt, :now)
                        """)
                .param("id", UuidV7.generate())
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("hash", Secrets.hash(refreshToken))
                .param("expiresAt", Db.ts(now.plus(refreshTokenTtl)))
                .param("now", Db.ts(now))
                .update();
        return new Session(userId, tokenService.issueAccessToken(userId, sessionId), refreshToken);
    }

    /**
     * Rotation: the presented refresh token is revoked and a new pair is issued. A token that was
     * already exchanged, presented again after the grace, ends its session: two parties hold it.
     * The refusal does not roll that back.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Session rotate(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw loginAgain();
        }
        String hash = Secrets.hash(refreshToken);
        lockOwner(hash);
        Instant now = Db.now();
        // Single statement so the same refresh token cannot be used twice concurrently.
        Optional<Rotated> rotated = jdbc.sql("""
                        UPDATE refresh_tokens t
                           SET revoked_at = :now, rotated = true
                          FROM users u
                         WHERE t.token_hash = :hash
                           AND t.revoked_at IS NULL
                           AND t.expires_at > :now
                           AND u.id = t.user_id AND u.status = 'active'
                        RETURNING t.user_id, t.session_id
                        """)
                .param("now", Db.ts(now))
                .param("hash", hash)
                .query((rs, n) -> new Rotated(Db.uuid(rs, "user_id"), Db.uuid(rs, "session_id")))
                .optional();
        if (rotated.isEmpty()) {
            // Within the grace it is most likely a second tab: refused, and it tries again.
            jdbc.sql("""
                            UPDATE refresh_tokens SET revoked_at = :now
                             WHERE revoked_at IS NULL
                               AND session_id = (SELECT session_id FROM refresh_tokens
                                                  WHERE token_hash = :hash AND rotated AND revoked_at < :graceEnd)
                            """)
                    .param("now", Db.ts(now))
                    .param("hash", hash)
                    .param("graceEnd", Db.ts(now.minus(reuseGrace)))
                    .update();
            throw loginAgain();
        }
        Rotated token = rotated.get();
        return issue(token.userId(), token.sessionId());
    }

    /** Logout: ends the token's whole session. An unknown or missing token changes nothing. */
    @Transactional
    public void revoke(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        String hash = Secrets.hash(refreshToken);
        lockOwner(hash);
        jdbc.sql("""
                        UPDATE refresh_tokens SET revoked_at = :now
                         WHERE revoked_at IS NULL
                           AND session_id = (SELECT session_id FROM refresh_tokens WHERE token_hash = :hash)
                        """)
                .param("now", Db.ts(Db.now()))
                .param("hash", hash)
                .update();
    }

    /**
     * Rotations, logouts and password changes of one user take turns, so that none of them
     * misses a token another is just issuing.
     */
    private void lockOwner(String tokenHash) {
        jdbc.sql("""
                        SELECT id FROM users
                         WHERE id = (SELECT user_id FROM refresh_tokens WHERE token_hash = :hash)
                           FOR NO KEY UPDATE
                        """)
                .param("hash", tokenHash)
                .query()
                .listOfRows();
    }

    /** Disconnects every browser of the user except the given session's (all, when null). */
    @Transactional
    public void revokeOthers(UUID userId, UUID keepSession) {
        jdbc.sql("""
                        UPDATE refresh_tokens SET revoked_at = :now
                         WHERE user_id = :userId AND revoked_at IS NULL
                           AND session_id IS DISTINCT FROM CAST(:keep AS uuid)
                        """)
                .param("now", Db.ts(Db.now()))
                .param("userId", userId)
                .param("keep", keepSession == null ? null : keepSession.toString(), java.sql.Types.VARCHAR)
                .update();
    }

    private static ApiException loginAgain() {
        return new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
    }
}
