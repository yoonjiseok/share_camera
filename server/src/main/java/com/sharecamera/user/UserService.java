package com.sharecamera.user;

import com.sharecamera.auth.ProviderUnlinkService;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.subscription.RoomCoverage;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private static final int NICKNAME_MAX_LENGTH = 20;
    private static final Pattern PROFILE_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private final JdbcClient jdbc;
    private final PhotoRemover photoRemover;
    private final ProviderUnlinkService unlinkService;
    private final RoomCoverage coverage;

    public UserService(
            JdbcClient jdbc, PhotoRemover photoRemover, ProviderUnlinkService unlinkService, RoomCoverage coverage) {
        this.jdbc = jdbc;
        this.coverage = coverage;
        this.photoRemover = photoRemover;
        this.unlinkService = unlinkService;
    }

    public boolean isActive(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM users WHERE id = :id AND status = 'active'")
                        .param("id", userId)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    public UserResponse get(UUID userId) {
        return jdbc.sql("""
                        SELECT id, nickname, profile_color, age_confirmed_at IS NOT NULL AS age_confirmed
                          FROM users
                         WHERE id = :id AND status = 'active'
                        """)
                .param("id", userId)
                .query((rs, n) -> new UserResponse(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        rs.getString("profile_color"),
                        rs.getBoolean("age_confirmed")))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요."));
    }

    public void requireAgeConfirmed(UUID userId) {
        if (!get(userId).ageConfirmed()) {
            throw new ApiException(ErrorCode.AGE_NOT_CONFIRMED, "만 14세 이상인지 먼저 확인해 주세요.");
        }
    }

    /** Null fields are left unchanged. */
    @Transactional
    public UserResponse update(UUID userId, String nickname, String profileColor, Boolean ageConfirmed) {
        if (nickname != null) {
            String value = Texts.requireName(
                    nickname, NICKNAME_MAX_LENGTH, "닉네임은 1~" + NICKNAME_MAX_LENGTH + "자로 입력해 주세요.");
            jdbc.sql("UPDATE users SET nickname = :nickname WHERE id = :id")
                    .param("nickname", value)
                    .param("id", userId)
                    .update();
        }
        if (profileColor != null) {
            if (!PROFILE_COLOR.matcher(profileColor).matches()) {
                throw new ApiException(ErrorCode.VALIDATION, "프로필 색 형식이 올바르지 않아요.");
            }
            jdbc.sql("UPDATE users SET profile_color = :color WHERE id = :id")
                    .param("color", profileColor)
                    .param("id", userId)
                    .update();
        }
        if (ageConfirmed != null) {
            // Confirmation can be given but not taken back.
            if (!ageConfirmed) {
                throw new ApiException(ErrorCode.VALIDATION, "만 14세 이상만 이용할 수 있어요.");
            }
            jdbc.sql("UPDATE users SET age_confirmed_at = :now WHERE id = :id AND age_confirmed_at IS NULL")
                    .param("now", Db.ts(Db.now()))
                    .param("id", userId)
                    .update();
        }
        return get(userId);
    }

    @Transactional
    public void registerDevice(UUID userId, String platform, String pushToken) {
        if (!"ios".equals(platform) && !"android".equals(platform)) {
            throw new ApiException(ErrorCode.VALIDATION, "기기 종류가 올바르지 않아요.");
        }
        if (pushToken == null || pushToken.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "알림 정보가 비어 있어요.");
        }
        OffsetDateTime now = Db.ts(Db.now());
        // A push token belongs to one device; if another account logs in on it, the token moves.
        jdbc.sql("""
                        INSERT INTO devices (id, user_id, platform, push_token, created_at, updated_at)
                        VALUES (:id, :userId, :platform, :pushToken, :now, :now)
                        ON CONFLICT (push_token) DO UPDATE
                           SET user_id = EXCLUDED.user_id,
                               platform = EXCLUDED.platform,
                               updated_at = EXCLUDED.updated_at
                        """)
                .param("id", UuidV7.generate())
                .param("userId", userId)
                .param("platform", platform)
                .param("pushToken", pushToken)
                .param("now", now)
                .update();
    }

    /** Logout on a device: forget its push token. Only the caller's own token can be removed. */
    @Transactional
    public void unregisterDevice(UUID userId, String pushToken) {
        if (pushToken == null || pushToken.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION, "알림 정보가 비어 있어요.");
        }
        jdbc.sql("DELETE FROM devices WHERE user_id = :userId AND push_token = :pushToken")
                .param("userId", userId)
                .param("pushToken", pushToken)
                .update();
    }

    /**
     * Withdrawal (CLAUDE.md "탈퇴"): take out every photo the user uploaded (their files are
     * queued for deletion), erase login identities and device info, blank the nickname.
     * A subscriber who withdraws no longer covers their rooms: rooms without another
     * subscriber stop being subscribed rooms. The store subscription itself is the user's to
     * cancel in the store; the server cannot end it.
     *
     * What the Kakao unlink / Apple token revocation needs is queued here, in the same
     * transaction; the provider is called after the commit (see ProviderUnlinkService), so
     * withdrawal succeeds whether or not the provider can be reached.
     */
    @Transactional
    public void withdraw(UUID userId) {
        Instant at = Db.now();
        // Read before the memberships end; the rooms are re-judged at the end of this method.
        // Their row locks are taken first, before any gathering lock (lock order: room, gathering).
        List<UUID> coveredRooms = coverage.hasActiveSubscription(userId) ? coverage.roomsOf(userId) : List.of();
        coveredRooms.forEach(coverage::lockRoom);
        photoRemover.removeAllOfUploader(userId, at);
        OffsetDateTime now = Db.ts(at);
        jdbc.sql("UPDATE room_members SET left_at = :now WHERE user_id = :id AND left_at IS NULL")
                .param("now", now)
                .param("id", userId)
                .update();
        unlinkService.enqueue(userId, at);
        jdbc.sql("DELETE FROM auth_identities WHERE user_id = :id").param("id", userId).update();
        jdbc.sql("DELETE FROM devices WHERE user_id = :id").param("id", userId).update();
        jdbc.sql("DELETE FROM refresh_tokens WHERE user_id = :id").param("id", userId).update();
        jdbc.sql("""
                        UPDATE users
                           SET nickname = NULL, status = 'deleted', deleted_at = :now
                         WHERE id = :id
                        """)
                .param("now", now)
                .param("id", userId)
                .update();
        for (UUID roomId : coveredRooms) {
            coverage.endedUnlessStillSubscribed(roomId, at);
        }
    }
}
