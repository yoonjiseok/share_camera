package com.sharecamera.block;

import com.sharecamera.auth.AuthInterceptor;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Blocks (CLAUDE.md "차단"): the blocker no longer sees the blocked user's photos in album
 * listings. The blocked user is not told and sees no difference.
 */
@RestController
public class BlockController {

    public record BlockedUser(UUID userId, String nickname, String profileColor) {}

    public record BlockListResponse(List<BlockedUser> users) {}

    private final JdbcClient jdbc;

    public BlockController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/v1/blocks")
    public BlockListResponse list(@RequestAttribute(AuthInterceptor.USER_ID) UUID userId) {
        return new BlockListResponse(jdbc.sql("""
                        SELECT u.id, u.nickname, u.profile_color
                          FROM blocks b
                          JOIN users u ON u.id = b.blocked_id
                         WHERE b.blocker_id = :userId
                         ORDER BY b.created_at DESC, u.id
                        """)
                .param("userId", userId)
                .query((rs, n) ->
                        new BlockedUser(Db.uuid(rs, "id"), rs.getString("nickname"), rs.getString("profile_color")))
                .list());
    }

    @PutMapping("/v1/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void block(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("userId") UUID blockedId) {
        if (blockedId.equals(userId)) {
            throw new ApiException(ErrorCode.VALIDATION, "나 자신은 차단할 수 없어요.");
        }
        // Only someone met in a room, now or earlier; anyone else does not exist for the caller.
        boolean met = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM room_members mine
                                         JOIN room_members theirs ON theirs.room_id = mine.room_id
                                        WHERE mine.user_id = :userId AND theirs.user_id = :blockedId)
                        """)
                .param("userId", userId)
                .param("blockedId", blockedId)
                .query(Boolean.class)
                .single();
        if (!met) {
            throw new ApiException(ErrorCode.NOT_FOUND, "사용자를 찾을 수 없어요.");
        }
        jdbc.sql("""
                        INSERT INTO blocks (blocker_id, blocked_id, created_at)
                        VALUES (:blockerId, :blockedId, :now)
                        ON CONFLICT (blocker_id, blocked_id) DO NOTHING
                        """)
                .param("blockerId", userId)
                .param("blockedId", blockedId)
                .param("now", Db.ts(Db.now()))
                .update();
    }

    @DeleteMapping("/v1/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(
            @RequestAttribute(AuthInterceptor.USER_ID) UUID userId, @PathVariable("userId") UUID blockedId) {
        jdbc.sql("DELETE FROM blocks WHERE blocker_id = :blockerId AND blocked_id = :blockedId")
                .param("blockerId", userId)
                .param("blockedId", blockedId)
                .update();
    }
}
