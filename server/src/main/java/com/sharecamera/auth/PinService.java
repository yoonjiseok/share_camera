package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The optional 6-digit password of a participant (CLAUDE.md "비밀번호 정하기", "비밀번호로
 * 되찾기"). Neither the password nor its hash is ever logged.
 */
@Service
public class PinService {

    /** A participant offered on the "전에 참여했어요" screen. */
    public record PinMember(UUID id, String nickname, String profileColor) {}

    /**
     * @param failedCount wrong passwords in a row, cleared by a success
     * @param windowStartedAt the first wrong password of the current window; null before any
     * @param windowFailedCount wrong passwords since then, successes in between included
     */
    private record Stored(
            String hash, int failedCount, Instant lockedUntil, Instant windowStartedAt, int windowFailedCount) {}

    private enum Outcome {
        OK,
        WRONG,
        LOCKED,
        BLOCKED
    }

    private record Attempt(Outcome outcome, SessionService.Session session, Instant lockedUntil) {}

    private static final Pattern SIX_DIGITS = Pattern.compile("[0-9]{6}");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PinHasher hasher;
    private final SessionService sessions;
    private final Clock clock;
    private final AppProperties.Pin config;

    public PinService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PinHasher hasher,
            SessionService sessions,
            Clock clock,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.hasher = hasher;
        this.sessions = sessions;
        this.clock = clock;
        this.config = properties.pin();
    }

    public static void requireValid(String pin) {
        if (pin == null || !SIX_DIGITS.matcher(pin).matches()) {
            throw new ApiException(ErrorCode.VALIDATION, "비밀번호는 숫자 6자리로 정해 주세요.");
        }
    }

    /**
     * For a password being set: six digits that are not one repeated digit or a straight run
     * (000000, 123456, 654321), the first things anyone would try on every member of a room.
     */
    public static void requireAcceptable(String pin) {
        requireValid(pin);
        boolean same = true;
        boolean up = true;
        boolean down = true;
        for (int i = 1; i < pin.length(); i++) {
            int step = pin.charAt(i) - pin.charAt(i - 1);
            same &= step == 0;
            up &= step == 1;
            down &= step == -1;
        }
        if (same || up || down) {
            throw new ApiException(ErrorCode.VALIDATION, "너무 쉬운 비밀번호예요. 다른 숫자로 정해 주세요.");
        }
    }

    /** The hash to store. Slow on purpose: call it outside any transaction. */
    public String hash(String pin) {
        return hasher.limited(() -> hasher.hash(pin));
    }

    /** The first password of a participant being created in the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void setInitial(UUID userId, String hash) {
        store(userId, hash);
    }

    /**
     * Sets or changes the password. Changing disconnects every other browser.
     *
     * @param keepSession the calling browser's session
     */
    public void set(UUID userId, String pin, UUID keepSession) {
        requireAcceptable(pin);
        // Hashed before the transaction so no row lock is held meanwhile.
        String hash = hash(pin);
        replace(userId, hash, keepSession);
    }

    /** Removing disconnects every other browser too. */
    public void remove(UUID userId, UUID keepSession) {
        replace(userId, null, keepSession);
    }

    private void replace(UUID userId, String hash, UUID keepSession) {
        tx.executeWithoutResult(status -> {
            // The user row lock orders this against a recovery or a token rotation in flight.
            boolean had = jdbc.sql(
                            "SELECT pin_hash IS NOT NULL FROM users WHERE id = :id AND status = 'active' FOR NO KEY UPDATE")
                    .param("id", userId)
                    .query(Boolean.class)
                    .optional()
                    .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요."));
            // A participant linked to Kakao comes back with Kakao; no short password is kept
            // for an account that can create rooms or pay.
            boolean linked = jdbc.sql("SELECT EXISTS (SELECT 1 FROM auth_identities WHERE user_id = :id)")
                    .param("id", userId)
                    .query(Boolean.class)
                    .single();
            if (linked && hash != null) {
                throw new ApiException(ErrorCode.VALIDATION, "카카오로 연결되어 있어서 비밀번호가 필요 없어요.");
            }
            store(userId, hash);
            if (had) {
                sessions.revokeOthers(userId, keepSession);
            }
        });
    }

    private void store(UUID userId, String hash) {
        jdbc.sql("""
                        UPDATE users SET pin_hash = :hash, pin_failed_count = 0, pin_locked_until = NULL,
                               pin_window_started_at = NULL, pin_window_failed_count = 0
                         WHERE id = :id
                        """)
                .param("hash", hash)
                .param("id", userId)
                .update();
    }

    /**
     * The room's current members who can be recovered. A participant linked to Kakao is not
     * one of them: they come back with Kakao, so a six-digit password never opens an account
     * that can create rooms or pay.
     */
    public List<PinMember> membersWithPin(UUID roomId) {
        return jdbc.sql("""
                        SELECT u.id, u.nickname, u.profile_color
                          FROM room_members m
                          JOIN users u ON u.id = m.user_id
                         WHERE m.room_id = :roomId AND m.left_at IS NULL
                           AND u.status = 'active' AND u.pin_hash IS NOT NULL
                           AND NOT EXISTS (SELECT 1 FROM auth_identities a WHERE a.user_id = u.id)
                         ORDER BY m.joined_at, u.id
                        """)
                .param("roomId", roomId)
                .query((rs, n) ->
                        new PinMember(Db.uuid(rs, "id"), rs.getString("nickname"), rs.getString("profile_color")))
                .list();
    }

    /**
     * A new session for a current member of the room who knows their password. Every way of
     * failing answers the same, after one hash computation. After too many wrong passwords in
     * a row the participant cannot be recovered for a while, and after too many within one
     * window not until that window is over, whatever the password.
     */
    public SessionService.Session recover(UUID roomId, UUID userId, String pin) {
        requireValid(pin);
        if (userId == null) {
            throw new ApiException(ErrorCode.VALIDATION, "누구인지 골라 주세요.");
        }
        // The row lock is held from reading the count to writing it, so parallel guesses take
        // turns. The transaction commits for a wrong password too: the count must stay.
        Attempt attempt = hasher.limited(() -> tx.execute(status -> attempt(roomId, userId, pin)));
        return switch (attempt.outcome()) {
            case OK -> attempt.session();
            case WRONG -> throw new ApiException(ErrorCode.UNAUTHORIZED, "비밀번호를 확인해 주세요.");
            case LOCKED -> {
                long seconds = Duration.between(clock.instant(), attempt.lockedUntil()).toSeconds();
                long minutes = Math.max(1, (seconds + 59) / 60);
                throw new ApiException(
                        ErrorCode.RATE_LIMITED, "비밀번호를 여러 번 틀렸어요. " + minutes + "분 뒤에 다시 시도해 주세요.");
            }
            case BLOCKED -> throw new ApiException(
                    ErrorCode.RECOVERY_BLOCKED, "비밀번호를 너무 많이 틀렸어요. 내일 다시 시도해 주세요.");
        };
    }

    private Attempt attempt(UUID roomId, UUID userId, String pin) {
        Optional<Stored> found = jdbc.sql("""
                        SELECT u.pin_hash, u.pin_failed_count, u.pin_locked_until,
                               u.pin_window_started_at, u.pin_window_failed_count
                          FROM users u
                         WHERE u.id = :userId AND u.status = 'active' AND u.pin_hash IS NOT NULL
                           AND NOT EXISTS (SELECT 1 FROM auth_identities a WHERE a.user_id = u.id)
                           AND EXISTS (SELECT 1 FROM room_members m
                                        WHERE m.room_id = :roomId AND m.user_id = u.id AND m.left_at IS NULL)
                           FOR NO KEY UPDATE OF u
                        """)
                .param("userId", userId)
                .param("roomId", roomId)
                .query((rs, n) -> new Stored(
                        rs.getString("pin_hash"),
                        rs.getInt("pin_failed_count"),
                        Db.instant(rs, "pin_locked_until"),
                        Db.instant(rs, "pin_window_started_at"),
                        rs.getInt("pin_window_failed_count")))
                .optional();
        if (found.isEmpty()) {
            hasher.matchNothing(pin);
            return new Attempt(Outcome.WRONG, null, null);
        }

        Stored stored = found.get();
        Instant now = clock.instant();
        boolean inWindow = stored.windowStartedAt() != null
                && now.isBefore(stored.windowStartedAt().plus(config.failureWindow()));
        if (inWindow && stored.windowFailedCount() >= config.maxFailuresPerWindow()) {
            return new Attempt(Outcome.BLOCKED, null, null);
        }
        if (stored.lockedUntil() != null && stored.lockedUntil().isAfter(now)) {
            return new Attempt(Outcome.LOCKED, null, stored.lockedUntil());
        }
        if (hasher.matches(pin, stored.hash())) {
            // The window stays: its count is of wrong passwords, whoever typed them.
            jdbc.sql("UPDATE users SET pin_failed_count = 0, pin_locked_until = NULL WHERE id = :id")
                    .param("id", userId)
                    .update();
            return new Attempt(Outcome.OK, sessions.issue(userId), null);
        }
        // An expired lock gives a fresh set of tries.
        int failed = (stored.lockedUntil() == null ? stored.failedCount() : 0) + 1;
        Instant lockedUntil = failed >= config.maxFailures() ? now.plus(config.lockout()) : null;
        jdbc.sql("""
                        UPDATE users SET pin_failed_count = :failed, pin_locked_until = :until,
                               pin_window_started_at = :windowStartedAt, pin_window_failed_count = :windowFailed
                         WHERE id = :id
                        """)
                .param("failed", failed)
                .param("until", lockedUntil == null ? null : Db.ts(lockedUntil), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("windowStartedAt", Db.ts(inWindow ? stored.windowStartedAt() : now))
                .param("windowFailed", inWindow ? stored.windowFailedCount() + 1 : 1)
                .param("id", userId)
                .update();
        return new Attempt(Outcome.WRONG, null, null);
    }
}
