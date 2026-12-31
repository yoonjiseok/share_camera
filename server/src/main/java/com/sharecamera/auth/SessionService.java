package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Secrets;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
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
 *
 * <p>A browser that never received the answer of a rotation still holds the old token. As long
 * as the token issued in its place was not used, presenting the old one again takes that
 * successor back and issues a new one. This is safe because it cannot stay hidden: whoever
 * replays an old token leaves the real browser holding a superseded one, and when that one is
 * presented the whole session ends, the replayer's tokens included.
 *
 * <p>A participant may be signed in on several browsers, up to a cap: a new session beyond it
 * ends the least recently used ones.
 */
@Service
public class SessionService {

    public record Session(UUID userId, String accessToken, String refreshToken) {}

    /** The token that is being replaced. */
    private record Claimed(UUID id, UUID userId, UUID sessionId) {}

    private record Issued(UUID id, Session session) {}

    private final JdbcClient jdbc;
    private final TokenService tokenService;
    private final Duration refreshTokenTtl;
    private final Duration reuseGrace;
    private final int maxPerUser;

    public SessionService(JdbcClient jdbc, TokenService tokenService, AppProperties properties) {
        this.jdbc = jdbc;
        this.tokenService = tokenService;
        this.refreshTokenTtl = properties.auth().refreshTokenTtl();
        this.reuseGrace = properties.auth().refreshReuseGrace();
        this.maxPerUser = properties.session().maxPerUser();
    }

    /**
     * A session for one more browser. Over the cap, the sessions rotated or started longest
     * ago end; never this one.
     */
    @Transactional
    public Session issue(UUID userId) {
        lockUser(userId);
        UUID sessionId = UuidV7.generate();
        Session session = issue(userId, sessionId).session();
        endBeyondCap(userId, sessionId);
        return session;
    }

    private void endBeyondCap(UUID userId, UUID newSessionId) {
        jdbc.sql("""
                        UPDATE refresh_tokens SET revoked_at = :now
                         WHERE user_id = :userId AND revoked_at IS NULL
                           AND session_id IN (SELECT session_id FROM refresh_tokens
                                               WHERE user_id = :userId AND session_id <> :newSessionId
                                                 AND revoked_at IS NULL AND expires_at > :now
                                               GROUP BY session_id
                                               ORDER BY max(created_at) DESC, session_id DESC
                                              OFFSET :keep)
                        """)
                .param("now", Db.ts(Db.now()))
                .param("userId", userId)
                .param("newSessionId", newSessionId)
                .param("keep", maxPerUser - 1)
                .update();
    }

    /**
     * Ends every session of the user but the one of the presented refresh token, which is not
     * exchanged. The token has to be the user's current one, or one whose successor is still
     * unused (the answer of a rotation that never arrived, or another tab's just now).
     */
    @Transactional
    public void revokeOthers(UUID userId, String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw loginAgain();
        }
        lockUser(userId);
        Instant now = Db.now();
        record Presented(UUID sessionId, boolean current, boolean justExchanged) {}
        Presented presented = jdbc.sql("""
                        SELECT t.session_id,
                               t.revoked_at IS NULL
                                 OR (t.rotated AND EXISTS (SELECT 1 FROM refresh_tokens s
                                                            WHERE s.id = t.replaced_by AND s.revoked_at IS NULL
                                                              AND s.expires_at > :now)) AS current,
                               COALESCE(t.rotated AND t.revoked_at >= :graceEnd, false) AS just_exchanged
                          FROM refresh_tokens t
                         WHERE t.token_hash = :hash AND t.user_id = :userId AND t.expires_at > :now
                        """)
                .param("hash", Secrets.hash(refreshToken))
                .param("userId", userId)
                .param("now", Db.ts(now))
                .param("graceEnd", Db.ts(now.minus(reuseGrace)))
                .query((rs, n) -> new Presented(
                        Db.uuid(rs, "session_id"), rs.getBoolean("current"), rs.getBoolean("just_exchanged")))
                .optional()
                .orElseThrow(SessionService::loginAgain);
        if (!presented.current()) {
            throw presented.justExchanged() ? tryAgain() : loginAgain();
        }
        jdbc.sql("""
                        UPDATE refresh_tokens SET revoked_at = :now
                         WHERE user_id = :userId AND session_id <> :sessionId AND revoked_at IS NULL
                        """)
                .param("now", Db.ts(now))
                .param("userId", userId)
                .param("sessionId", presented.sessionId())
                .update();
    }

    /** Live sessions of the user other than the given one. */
    public int countOthers(UUID userId, UUID sessionId) {
        return jdbc.sql("""
                        SELECT count(DISTINCT session_id) FROM refresh_tokens
                         WHERE user_id = :userId AND session_id <> :sessionId
                           AND revoked_at IS NULL AND expires_at > :now
                        """)
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("now", Db.ts(Db.now()))
                .query(Integer.class)
                .single();
    }

    private Issued issue(UUID userId, UUID sessionId) {
        Instant now = Db.now();
        String refreshToken = Secrets.generate();
        UUID id = UuidV7.generate();
        jdbc.sql("""
                        INSERT INTO refresh_tokens (id, user_id, session_id, token_hash, expires_at, created_at)
                        VALUES (:id, :userId, :sessionId, :hash, :expiresAt, :now)
                        """)
                .param("id", id)
                .param("userId", userId)
                .param("sessionId", sessionId)
                .param("hash", Secrets.hash(refreshToken))
                .param("expiresAt", Db.ts(now.plus(refreshTokenTtl)))
                .param("now", Db.ts(now))
                .update();
        return new Issued(id, new Session(userId, tokenService.issueAccessToken(userId, sessionId), refreshToken));
    }

    /**
     * Rotation: the presented refresh token is revoked and a new pair is issued.
     *
     * <p>Presented again after the grace, it gets a new pair once more if its successor is
     * still unused (the answer was lost, see the class comment); if the successor was used, or
     * the presented token was itself superseded, two parties hold the session and it ends.
     * Within the grace it is refused and nothing changes: most likely a second tab, which
     * tries again with the cookie the first one received. The refusal does not roll back.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Session rotate(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw loginAgain();
        }
        String hash = Secrets.hash(refreshToken);
        lockOwner(hash);
        Instant now = Db.now();
        Instant graceEnd = now.minus(reuseGrace);
        // Single statement so the same refresh token cannot be used twice concurrently.
        Optional<Claimed> claimed = jdbc.sql("""
                        UPDATE refresh_tokens t
                           SET revoked_at = :now, rotated = true
                          FROM users u
                         WHERE t.token_hash = :hash
                           AND t.revoked_at IS NULL
                           AND t.expires_at > :now
                           AND u.id = t.user_id AND u.status = 'active'
                        RETURNING t.id, t.user_id, t.session_id
                        """)
                .param("now", Db.ts(now))
                .param("hash", hash)
                .query((rs, n) -> claimed(rs))
                .optional()
                .or(() -> takeBackSuccessor(hash, now, graceEnd));
        if (claimed.isEmpty()) {
            jdbc.sql("""
                            UPDATE refresh_tokens SET revoked_at = :now
                             WHERE revoked_at IS NULL
                               AND session_id = (SELECT session_id FROM refresh_tokens
                                                  WHERE token_hash = :hash AND (rotated OR superseded)
                                                    AND revoked_at < :graceEnd)
                            """)
                    .param("now", Db.ts(now))
                    .param("hash", hash)
                    .param("graceEnd", Db.ts(graceEnd))
                    .update();
            // Exchanged moments ago: nothing is decided yet. The browser asks again, with the
            // cookie another tab received or, once the grace is over, for a second exchange.
            boolean justExchanged = jdbc.sql("""
                            SELECT EXISTS (SELECT 1 FROM refresh_tokens
                                            WHERE token_hash = :hash AND rotated
                                              AND revoked_at >= :graceEnd AND expires_at > :now)
                            """)
                    .param("hash", hash)
                    .param("graceEnd", Db.ts(graceEnd))
                    .param("now", Db.ts(now))
                    .query(Boolean.class)
                    .single();
            if (justExchanged) {
                throw tryAgain();
            }
            throw loginAgain();
        }
        Claimed old = claimed.get();
        Issued next = issue(old.userId(), old.sessionId());
        // The grace counts from the latest exchange of the old token.
        jdbc.sql("UPDATE refresh_tokens SET replaced_by = :next, revoked_at = :now WHERE id = :id")
                .param("next", next.id())
                .param("now", Db.ts(now))
                .param("id", old.id())
                .update();
        return next.session();
    }

    /**
     * For an already exchanged token whose successor was never used and is still good: marks
     * the successor superseded and answers the exchanged token, to be replaced again.
     */
    private Optional<Claimed> takeBackSuccessor(String hash, Instant now, Instant graceEnd) {
        return jdbc.sql("""
                        UPDATE refresh_tokens s
                           SET revoked_at = :now, superseded = true
                          FROM refresh_tokens t, users u
                         WHERE t.token_hash = :hash AND t.rotated AND t.revoked_at < :graceEnd
                           AND t.expires_at > :now
                           AND s.id = t.replaced_by AND s.revoked_at IS NULL AND s.expires_at > :now
                           AND u.id = t.user_id AND u.status = 'active'
                        RETURNING t.id, t.user_id, t.session_id
                        """)
                .param("now", Db.ts(now))
                .param("hash", hash)
                .param("graceEnd", Db.ts(graceEnd))
                .query((rs, n) -> claimed(rs))
                .optional();
    }

    private static Claimed claimed(ResultSet rs) throws SQLException {
        return new Claimed(Db.uuid(rs, "id"), Db.uuid(rs, "user_id"), Db.uuid(rs, "session_id"));
    }

    /**
     * Whether an access token of this session is still to be honoured: the user is active and
     * the session holds a refresh token that is neither revoked nor expired.
     */
    public boolean isLive(UUID userId, UUID sessionId) {
        if (sessionId == null) {
            return false;
        }
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM refresh_tokens t
                                         JOIN users u ON u.id = t.user_id
                                        WHERE t.session_id = :sessionId AND t.user_id = :userId
                                          AND t.revoked_at IS NULL AND t.expires_at > :now
                                          AND u.status = 'active')
                        """)
                .param("sessionId", sessionId)
                .param("userId", userId)
                .param("now", Db.ts(Db.now()))
                .query(Boolean.class)
                .single();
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
     * Rotations, logouts and new sessions of one user take turns, so that none of them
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

    private void lockUser(UUID userId) {
        jdbc.sql("SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE")
                .param("id", userId)
                .query()
                .listOfRows();
    }

    /** Disconnects every browser of the user. */
    @Transactional
    public void revokeAll(UUID userId) {
        jdbc.sql("""
                        UPDATE refresh_tokens SET revoked_at = :now
                         WHERE user_id = :userId AND revoked_at IS NULL
                        """)
                .param("now", Db.ts(Db.now()))
                .param("userId", userId)
                .update();
    }

    private static ApiException tryAgain() {
        return new ApiException(ErrorCode.REFRESH_RETRY, "잠시 뒤 다시 시도해 주세요.");
    }

    private static ApiException loginAgain() {
        return new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
    }
}
