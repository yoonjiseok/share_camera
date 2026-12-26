package com.sharecamera.auth;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.user.AccountMerger;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** The ways into a participant other than joining: Kakao login and Kakao link. See also {@link PinService}. */
@Service
public class AuthService {

    public record KakaoLogin(SessionService.Session session, boolean isNewUser) {}

    /** @param merged the caller was merged into the participant who already had this Kakao account */
    public record KakaoLink(SessionService.Session session, boolean merged) {}

    private static final String KAKAO = "kakao";

    private final KakaoLoginClient kakaoClient;
    private final SessionService sessions;
    private final AccountMerger merger;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public AuthService(
            KakaoLoginClient kakaoClient,
            SessionService sessions,
            AccountMerger merger,
            JdbcClient jdbc,
            TransactionTemplate tx) {
        this.kakaoClient = kakaoClient;
        this.sessions = sessions;
        this.merger = merger;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** Logs in as the participant linked to this Kakao account; a first login creates one. */
    public KakaoLogin login(String code, String redirectUri) {
        // Network calls to Kakao happen outside the database transaction.
        String kakaoUserId = verify(code, redirectUri);
        return tx.execute(status -> {
            Optional<UUID> existing = findByKakao(kakaoUserId);
            if (existing.isPresent()) {
                return new KakaoLogin(sessions.issue(existing.get()), false);
            }
            UUID userId = UuidV7.generate();
            jdbc.sql("INSERT INTO users (id, status, created_at) VALUES (:id, 'active', :now)")
                    .param("id", userId)
                    .param("now", Db.ts(Db.now()))
                    .update();
            if (insertIdentity(userId, kakaoUserId)) {
                return new KakaoLogin(sessions.issue(userId), true);
            }
            // Lost the race against another first login: drop the row just created and use the winner's.
            jdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId).update();
            return new KakaoLogin(sessions.issue(requireByKakao(kakaoUserId)), false);
        });
    }

    /**
     * Links the Kakao account to the caller. When the account already belongs to another
     * participant, the caller is merged into that one (CLAUDE.md "카카오 연결") and the answer
     * is a session for it.
     */
    public KakaoLink link(UUID userId, String code, String redirectUri) {
        String kakaoUserId = verify(code, redirectUri);
        return tx.execute(status -> {
            // Serializes two links of the same participant.
            boolean active = !jdbc.sql("SELECT id FROM users WHERE id = :id AND status = 'active' FOR UPDATE")
                    .param("id", userId)
                    .query((rs, n) -> Db.uuid(rs, "id"))
                    .list()
                    .isEmpty();
            if (!active) {
                throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
            }
            Optional<String> linked = jdbc.sql(
                            "SELECT provider_user_id FROM auth_identities WHERE user_id = :userId AND provider = 'kakao'")
                    .param("userId", userId)
                    .query(String.class)
                    .optional();
            if (linked.isPresent()) {
                if (!linked.get().equals(kakaoUserId)) {
                    throw new ApiException(ErrorCode.KAKAO_ALREADY_LINKED, "이미 다른 카카오 계정이 연결되어 있어요.");
                }
                return new KakaoLink(sessions.issue(userId), false);
            }
            // ON CONFLICT waits for a concurrent link of the same account before deciding.
            if (insertIdentity(userId, kakaoUserId)) {
                // Whoever else is signed in as this participant (the password) is signed out.
                sessions.revokeOthers(userId, null);
                return new KakaoLink(sessions.issue(userId), false);
            }
            // Gone: the account that had it was withdrawn a moment ago.
            UUID target = findByKakao(kakaoUserId).orElseThrow(AccountMerger::accountGone);
            merger.merge(userId, target, Db.now());
            sessions.revokeOthers(userId, null);
            sessions.revokeOthers(target, null);
            return new KakaoLink(sessions.issue(target), true);
        });
    }

    private String verify(String code, String redirectUri) {
        if (code == null || code.isBlank() || redirectUri == null || redirectUri.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "로그인 정보가 비어 있어요.");
        }
        String kakaoUserId = kakaoClient.kakaoUserId(code, redirectUri);
        if (kakaoUserId == null || kakaoUserId.isBlank()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "로그인 정보를 확인할 수 없어요. 다시 로그인해 주세요.");
        }
        return kakaoUserId;
    }

    /** @return false when the Kakao account already belongs to someone */
    private boolean insertIdentity(UUID userId, String kakaoUserId) {
        Instant now = Db.now();
        boolean inserted = jdbc.sql("""
                        INSERT INTO auth_identities (id, user_id, provider, provider_user_id, created_at)
                        VALUES (:id, :userId, :provider, :providerUserId, :now)
                        ON CONFLICT (provider, provider_user_id) DO NOTHING
                        """)
                        .param("id", UuidV7.generate())
                        .param("userId", userId)
                        .param("provider", KAKAO)
                        .param("providerUserId", kakaoUserId)
                        .param("now", Db.ts(now))
                        .update()
                == 1;
        if (inserted) {
            // From now on the participant comes back with Kakao: the short password goes.
            jdbc.sql("UPDATE users SET pin_hash = NULL, pin_failed_count = 0, pin_locked_until = NULL WHERE id = :id")
                    .param("id", userId)
                    .update();
        }
        return inserted;
    }

    private Optional<UUID> findByKakao(String kakaoUserId) {
        return jdbc.sql("""
                        SELECT user_id FROM auth_identities
                         WHERE provider = 'kakao' AND provider_user_id = :providerUserId
                        """)
                .param("providerUserId", kakaoUserId)
                .query((rs, n) -> Db.uuid(rs, "user_id"))
                .optional();
    }

    private UUID requireByKakao(String kakaoUserId) {
        return findByKakao(kakaoUserId)
                .orElseThrow(() -> new IllegalStateException("auth identity vanished during login"));
    }
}
