package com.sharecamera.user;

import com.sharecamera.auth.ProviderUnlinkService;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.photo.PhotoRemover;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private static final Pattern PROFILE_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private final JdbcClient jdbc;
    private final PhotoRemover photoRemover;
    private final ProviderUnlinkService unlinkService;

    public UserService(JdbcClient jdbc, PhotoRemover photoRemover, ProviderUnlinkService unlinkService) {
        this.jdbc = jdbc;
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

    /**
     * Holds off a withdrawal until the caller's transaction ends, and refuses a participant who
     * is (being) withdrawn: nothing new is made for them. Taken before any room or gathering lock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockActive(UUID userId) {
        boolean active = !jdbc.sql("SELECT id FROM users WHERE id = :id AND status = 'active' FOR SHARE")
                .param("id", userId)
                .query()
                .listOfRows()
                .isEmpty();
        if (!active) {
            throw new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요.");
        }
    }

    /**
     * Refuses the participant's nickname when a current member of the room already has it.
     * The caller holds the participant's user row and the room row lock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNicknameFree(UUID userId, UUID roomId) {
        String nickname = get(userId).nickname();
        if (nickname != null) {
            requireNicknameFree(userId, nickname, List.of(roomId));
        }
    }

    private void requireNicknameFree(UUID userId, String nickname, List<UUID> roomIds) {
        if (roomIds.isEmpty()) {
            return;
        }
        String key = Nicknames.key(nickname);
        boolean taken = jdbc.sql("""
                        SELECT u.nickname FROM room_members m
                          JOIN users u ON u.id = m.user_id
                         WHERE m.room_id IN (:roomIds) AND m.left_at IS NULL AND m.user_id <> :userId
                           AND u.nickname IS NOT NULL
                        """)
                .param("roomIds", roomIds)
                .param("userId", userId)
                .query(String.class)
                .list()
                .stream()
                .anyMatch(other -> Nicknames.key(other).equals(key));
        if (taken) {
            throw new ApiException(ErrorCode.NICKNAME_TAKEN, "이 방에서 이미 쓰는 이름이에요. 다른 이름을 넣어 주세요.");
        }
    }

    /**
     * A nickname is one for all rooms, so a new one has to be free in every room the
     * participant is in. Changing only the case or spacing of one's own name is no new name,
     * also when it is a duplicate from before. Lock order as everywhere: user row, then room
     * rows by id.
     */
    private void rename(UUID userId, String nickname) {
        // Holds off the participant's own joins, so that the rooms below stay all of them.
        boolean renamed = jdbc.sql(
                        "SELECT nickname FROM users WHERE id = :id AND status = 'active' FOR NO KEY UPDATE")
                .param("id", userId)
                .query((rs, n) -> {
                    String current = rs.getString("nickname");
                    return current == null || !Nicknames.key(current).equals(Nicknames.key(nickname));
                })
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.UNAUTHORIZED, "다시 로그인해 주세요."));
        if (renamed) {
            // Not FOR UPDATE: an upload being started refers to the room and must not be in the way.
            List<UUID> roomIds = jdbc.sql("""
                            SELECT id FROM rooms
                             WHERE deleted_at IS NULL
                               AND id IN (SELECT room_id FROM room_members
                                           WHERE user_id = :userId AND left_at IS NULL)
                             ORDER BY id FOR NO KEY UPDATE
                            """)
                    .param("userId", userId)
                    .query((rs, n) -> Db.uuid(rs, "id"))
                    .list();
            requireNicknameFree(userId, nickname, roomIds);
        }
        jdbc.sql("UPDATE users SET nickname = :nickname WHERE id = :id")
                .param("nickname", nickname)
                .param("id", userId)
                .update();
    }

    public UserResponse get(UUID userId) {
        return jdbc.sql("""
                        SELECT u.id, u.nickname, u.profile_color, u.age_confirmed_at IS NOT NULL AS age_confirmed,
                               EXISTS (SELECT 1 FROM auth_identities a WHERE a.user_id = u.id) AS kakao_linked,
                               u.pin_hash IS NOT NULL AS has_pin
                          FROM users u
                         WHERE u.id = :id AND u.status = 'active'
                        """)
                .param("id", userId)
                .query((rs, n) -> new UserResponse(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        rs.getString("profile_color"),
                        rs.getBoolean("age_confirmed"),
                        rs.getBoolean("kakao_linked"),
                        rs.getBoolean("has_pin")))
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
            rename(userId, Nicknames.require(nickname));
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

    /**
     * A participant without login (CLAUDE.md "참여"): nickname, profile colour and the age
     * confirmation are all given at once. Runs in the joining transaction, so a refused join
     * leaves no user behind.
     */
    @Transactional
    public UUID createGuest(String nickname, String profileColor, Boolean ageConfirmed) {
        if (ageConfirmed == null || !ageConfirmed) {
            throw new ApiException(ErrorCode.AGE_NOT_CONFIRMED, "만 14세 이상만 이용할 수 있어요.");
        }
        if (nickname == null || profileColor == null) {
            throw new ApiException(ErrorCode.VALIDATION, "닉네임과 프로필 색을 정해 주세요.");
        }
        UUID userId = UuidV7.generate();
        jdbc.sql("INSERT INTO users (id, status, created_at) VALUES (:id, 'active', :now)")
                .param("id", userId)
                .param("now", Db.ts(Db.now()))
                .update();
        update(userId, nickname, profileColor, true);
        return userId;
    }

    /**
     * Withdrawal (CLAUDE.md "탈퇴"): take out every photo the user uploaded (their files are
     * queued for deletion), erase the Kakao identity, the browser tokens and the password,
     * blank the nickname.
     * Whoever pays a room's subscription has to cancel it first. A cancelled one stays with
     * the room until its paid period ends.
     *
     * What the Kakao unlink needs is queued here, in the same
     * transaction; the provider is called after the commit (see ProviderUnlinkService), so
     * withdrawal succeeds whether or not the provider can be reached.
     */
    @Transactional
    public void withdraw(UUID userId) {
        Instant at = Db.now();
        // Users first, as everywhere: a recovery or token rotation in flight finishes before.
        jdbc.sql("SELECT id FROM users WHERE id = :id FOR NO KEY UPDATE").param("id", userId).query().listOfRows();
        boolean paying = jdbc.sql("""
                        SELECT count(*) FROM subscriptions
                         WHERE payer_id = :id AND status = 'active' AND cancel_requested_at IS NULL
                        """)
                        .param("id", userId)
                        .query(Integer.class)
                        .single()
                > 0;
        if (paying) {
            throw new ApiException(ErrorCode.SUBSCRIPTION_ACTIVE, "구독 중인 방이 있어요. 먼저 해지한 뒤 탈퇴해 주세요.");
        }
        photoRemover.removeAllOfUploader(userId, at);
        OffsetDateTime now = Db.ts(at);
        jdbc.sql("UPDATE room_members SET left_at = :now WHERE user_id = :id AND left_at IS NULL")
                .param("now", now)
                .param("id", userId)
                .update();
        unlinkService.enqueue(userId, at);
        jdbc.sql("DELETE FROM auth_identities WHERE user_id = :id").param("id", userId).update();
        jdbc.sql("DELETE FROM refresh_tokens WHERE user_id = :id").param("id", userId).update();
        jdbc.sql("""
                        UPDATE users
                           SET nickname = NULL, pin_hash = NULL, pin_failed_count = 0, pin_locked_until = NULL,
                               status = 'deleted', deleted_at = :now
                         WHERE id = :id
                        """)
                .param("now", now)
                .param("id", userId)
                .update();
    }
}
