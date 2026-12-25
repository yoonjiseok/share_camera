package com.sharecamera.auth;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.report.OperatorNotifier;
import com.sharecamera.report.OperatorNotifier.UnlinkNotice;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Disconnects the app from a withdrawn user's Kakao / Apple account (store review
 * requirement). Withdrawal itself never waits for or depends on the provider:
 *
 * 1. Inside the withdrawal transaction, {@link #enqueue} parks what the provider call needs
 *    in provider_unlinks (the login identities themselves are deleted there and then).
 * 2. Right after the commit, {@link #attemptForUser} makes the call once.
 * 3. A failed call stays queued; {@link #retryDue} (hourly job) tries again.
 * 4. After the give-up period the identifier is erased, an error is logged and the operator
 *    is notified, so a failed unlink is never lost silently and never kept forever.
 *
 * Provider user ids and tokens are never logged; rows are referred to by their own id.
 */
@Service
public class ProviderUnlinkService {

    private static final Logger log = LoggerFactory.getLogger(ProviderUnlinkService.class);
    private static final int MAX_PER_RUN = 200;

    private record Open(UUID id, UUID userId, String provider, String payload, int attempts, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final ProviderAccountClient client;
    private final TokenCipher cipher;
    private final OperatorNotifier operatorNotifier;
    private final Duration retryInterval;
    private final Duration giveUpAfter;

    public ProviderUnlinkService(
            JdbcClient jdbc,
            ProviderAccountClient client,
            TokenCipher cipher,
            OperatorNotifier operatorNotifier,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.client = client;
        this.cipher = cipher;
        this.operatorNotifier = operatorNotifier;
        this.retryInterval = properties.auth().unlink().retryInterval();
        this.giveUpAfter = properties.auth().unlink().giveUpAfter();
    }

    /**
     * Queues an unlink for each of the user's identities the server is able to unlink. Must
     * run in the withdrawal transaction, before the identities are deleted.
     *
     * Skipped (nothing queued): Kakao without an admin key; Apple without its keys, or
     * without a stored refresh token (the login did not send an authorization code).
     */
    public void enqueue(UUID userId, Instant now) {
        record Identity(String provider, String providerUserId, String appleRefreshTokenEnc) {}
        List<Identity> identities = jdbc.sql("""
                        SELECT provider, provider_user_id, apple_refresh_token_enc
                          FROM auth_identities WHERE user_id = :userId
                        """)
                .param("userId", userId)
                .query((rs, n) -> new Identity(
                        rs.getString("provider"),
                        rs.getString("provider_user_id"),
                        rs.getString("apple_refresh_token_enc")))
                .list();
        for (Identity identity : identities) {
            String payload = null;
            if (identity.provider().equals(AuthProvider.KAKAO.wire()) && client.kakaoEnabled()) {
                payload = identity.providerUserId();
            } else if (identity.provider().equals(AuthProvider.APPLE.wire())
                    && client.appleEnabled()
                    && cipher.enabled()) {
                // Stays encrypted while it waits.
                payload = identity.appleRefreshTokenEnc();
            }
            if (payload == null) {
                continue;
            }
            jdbc.sql("""
                            INSERT INTO provider_unlinks (id, user_id, provider, payload, next_attempt_at, created_at)
                            VALUES (:id, :userId, :provider, :payload, :now, :now)
                            """)
                    .param("id", UuidV7.generate())
                    .param("userId", userId)
                    .param("provider", identity.provider())
                    .param("payload", payload)
                    .param("now", Db.ts(now))
                    .update();
        }
    }

    /** First attempt, right after the withdrawal committed. Never throws. */
    public void attemptForUser(UUID userId) {
        try {
            process(
                    jdbc.sql(OPEN_SELECT + " AND user_id = :userId ORDER BY id")
                            .param("userId", userId)
                            .query(ProviderUnlinkService::mapOpen)
                            .list(),
                    Db.now());
        } catch (RuntimeException e) {
            log.error("Provider unlink after withdrawal failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Retries the open unlinks that are due.
     *
     * @return number of unlinks that succeeded
     */
    public int retryDue(Instant now) {
        return process(
                jdbc.sql(OPEN_SELECT + " AND next_attempt_at <= :now ORDER BY next_attempt_at, id LIMIT :limit")
                        .param("now", Db.ts(now))
                        .param("limit", MAX_PER_RUN)
                        .query(ProviderUnlinkService::mapOpen)
                        .list(),
                now);
    }

    private static final String OPEN_SELECT = """
            SELECT id, user_id, provider, payload, attempts, created_at FROM provider_unlinks
             WHERE done_at IS NULL AND gave_up_at IS NULL
            """;

    private static Open mapOpen(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new Open(
                Db.uuid(rs, "id"),
                Db.uuid(rs, "user_id"),
                rs.getString("provider"),
                rs.getString("payload"),
                rs.getInt("attempts"),
                Db.instant(rs, "created_at"));
    }

    private int process(List<Open> open, Instant now) {
        int done = 0;
        for (Open unlink : open) {
            try {
                if (unlink.provider().equals(AuthProvider.KAKAO.wire())) {
                    client.unlinkKakao(unlink.payload());
                } else {
                    client.revokeApple(cipher.decrypt(unlink.payload()));
                }
            } catch (RuntimeException e) {
                failed(unlink, now, e);
                continue;
            }
            // The identifier is erased the moment it is no longer needed.
            jdbc.sql("""
                            UPDATE provider_unlinks
                               SET done_at = :now, payload = NULL, attempts = attempts + 1
                             WHERE id = :id AND done_at IS NULL AND gave_up_at IS NULL
                            """)
                    .param("now", Db.ts(now))
                    .param("id", unlink.id())
                    .update();
            done++;
        }
        return done;
    }

    private void failed(Open unlink, Instant now, RuntimeException cause) {
        int attempts = unlink.attempts() + 1;
        if (now.isBefore(unlink.createdAt().plus(giveUpAfter))) {
            // Type only: the message could contain an identifier.
            log.warn(
                    "Provider unlink {} ({}) failed, attempt {}: {}",
                    unlink.id(),
                    unlink.provider(),
                    attempts,
                    cause.getClass().getSimpleName());
            jdbc.sql("""
                            UPDATE provider_unlinks SET attempts = :attempts, next_attempt_at = :next
                             WHERE id = :id AND done_at IS NULL AND gave_up_at IS NULL
                            """)
                    .param("attempts", attempts)
                    .param("next", Db.ts(now.plus(retryInterval)))
                    .param("id", unlink.id())
                    .update();
            return;
        }
        int gaveUp = jdbc.sql("""
                        UPDATE provider_unlinks
                           SET gave_up_at = :now, payload = NULL, attempts = :attempts
                         WHERE id = :id AND done_at IS NULL AND gave_up_at IS NULL
                        """)
                .param("now", Db.ts(now))
                .param("attempts", attempts)
                .param("id", unlink.id())
                .update();
        if (gaveUp == 0) {
            return;
        }
        log.error(
                "Provider unlink {} ({}) given up after {} attempts; the operator has to unlink user {} by hand",
                unlink.id(),
                unlink.provider(),
                attempts,
                unlink.userId());
        try {
            operatorNotifier.unlinkGaveUp(new UnlinkNotice(unlink.id(), unlink.userId(), unlink.provider(), attempts));
        } catch (RuntimeException e) {
            log.error("Operator notification for unlink {} failed: {}", unlink.id(), e.getClass().getSimpleName());
        }
    }
}
