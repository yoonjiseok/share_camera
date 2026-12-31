package com.sharecamera.plan;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The video caps of a prepaid room: videos per uploader, and video bytes of the room by tier.
 * Apart from the photo caps: neither counts towards the other. A decision that counts is made
 * under the room row lock.
 */
@Component
public class VideoCaps {

    /** @param mine the uploader's videos; roomBytes: the bytes of everyone's videos in the room */
    public record Usage(int mine, long roomBytes) {}

    private final JdbcClient jdbc;
    private final AppProperties.Video config;
    private final Duration pendingCountedFor;

    public VideoCaps(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.config = properties.video();
        this.pendingCountedFor = properties.limit().pendingCountedFor();
    }

    /**
     * @param except a row left out of the count (the one being decided on), or null
     * @param withPending also uploads under way, with the size they declared: all of the
     *     uploader's in {@code mine}; in {@code roomBytes} only the recent ones of current members.
     *     A video left out here is still held to the caps when it completes.
     */
    public Usage usage(UUID roomId, UUID uploaderId, UUID except, boolean withPending) {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE p.uploader_id = :uploaderId) AS mine,
                               COALESCE(sum(p.byte_size) FILTER (WHERE p.status = 'ready'
                                   OR (p.created_at > :countedSince AND EXISTS (
                                           SELECT 1 FROM room_members m
                                            WHERE m.room_id = p.room_id AND m.user_id = p.uploader_id
                                              AND m.left_at IS NULL))), 0) AS room_bytes
                          FROM photos p
                         WHERE p.room_id = :roomId AND p.media_type = 'video' AND p.id IS DISTINCT FROM :except
                           AND (p.status = 'ready' OR (p.status = 'pending' AND :withPending))
                        """)
                .param("countedSince", Db.ts(Db.now().minus(pendingCountedFor)))
                .param("uploaderId", uploaderId)
                .param("roomId", roomId)
                .param("except", except, java.sql.Types.OTHER)
                .param("withPending", withPending)
                .query((rs, n) -> new Usage(rs.getInt("mine"), rs.getLong("room_bytes")))
                .single();
    }

    public long roomBytesLimit(String tier) {
        return switch (tier) {
            case RoomPlans.TIER_SMALL -> config.smallRoomBytes();
            case RoomPlans.TIER_MEDIUM -> config.mediumRoomBytes();
            case RoomPlans.TIER_LARGE -> config.largeRoomBytes();
            default -> throw new IllegalStateException("unknown prepaid tier");
        };
    }

    /** The cap one more video of this size would break, or null. */
    public ErrorCode reached(String tier, Usage usage, long addedBytes) {
        if (usage.mine() >= config.perUploader()) {
            return ErrorCode.VIDEO_UPLOADER_CAP;
        }
        return usage.roomBytes() + addedBytes > roomBytesLimit(tier) ? ErrorCode.VIDEO_ROOM_CAP : null;
    }

    public ApiException refusal(ErrorCode code, String tier) {
        return new ApiException(
                code,
                code == ErrorCode.VIDEO_UPLOADER_CAP
                        ? "동영상은 한 사람이 " + config.perUploader() + "개까지 올릴 수 있어요."
                        : "이 방에 담을 수 있는 동영상 용량 " + size(roomBytesLimit(tier)) + "를 넘어요.");
    }

    /** "20GB"; binary units, as the caps are configured. */
    public static String size(long bytes) {
        long gib = 1L << 30;
        return bytes >= gib ? bytes / gib + "GB" : bytes / (1L << 20) + "MB";
    }
}
