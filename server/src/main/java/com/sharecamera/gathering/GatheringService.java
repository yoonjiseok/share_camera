package com.sharecamera.gathering;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.room.RoomService;
import com.sharecamera.user.UserService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GatheringService {

    private static final int NAME_MAX_LENGTH = 30;
    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final UserService userService;
    private final RoomPlans plans;
    private final GatheringStarts starts;
    private final Duration autoCloseAfter;
    private final Duration importWindow;
    private final int freeLimit;
    private final int limitWarningAt;

    public GatheringService(
            JdbcClient jdbc,
            RoomService roomService,
            UserService userService,
            RoomPlans plans,
            GatheringStarts starts,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.userService = userService;
        this.plans = plans;
        this.starts = starts;
        this.autoCloseAfter = properties.gathering().autoCloseAfter();
        this.importWindow = properties.gathering().importWindow();
        this.freeLimit = properties.limit().freePhotosPerGathering();
        this.limitWarningAt = properties.limit().approachingAt();
    }

    @Transactional
    public GatheringResponse start(UUID userId, UUID roomId, String name) {
        userService.requireAgeConfirmed(userId);

        String givenName = (name == null || name.isBlank())
                ? null
                : Texts.requireName(name, NAME_MAX_LENGTH, "모임 이름은 1~" + NAME_MAX_LENGTH + "자로 입력해 주세요.");

        // Serialize starts within a room so "is one open?", "is this the first?" and the
        // default name are judged consistently.
        roomService.lockRoom(roomId);
        // Asked under the lock: someone kicked meanwhile starts nothing.
        roomService.requireMember(roomId, userId);
        RoomPlans.Terms terms = plans.terms(roomId);
        if (terms.prepaid()) {
            throw new ApiException(ErrorCode.PREPAID_GATHERING_FIXED, "선결제 방은 행사 모임 하나만 있어요.");
        }
        String gatheringName = givenName != null ? givenName : defaultName(roomId);

        boolean hasOpen = jdbc.sql("SELECT count(*) FROM gatherings WHERE room_id = :roomId AND status = 'open'")
                        .param("roomId", roomId)
                        .query(Integer.class)
                        .single()
                > 0;
        if (hasOpen) {
            throw alreadyOpen();
        }
        if (terms.free() && starts.blockedUntil(roomId) != null) {
            String times = starts.perDay() == 1 ? "한 번" : starts.perDay() + "번";
            throw new ApiException(
                    ErrorCode.FREE_ROOM_DAILY_LIMIT, "무료 방은 하루에 모임을 " + times + "만 시작할 수 있어요");
        }
        // Taken under the room lock: the start that waited is stamped when it happens.
        Instant now = Db.now();
        // The room's first gathering has no photo limit.
        boolean isFirst = jdbc.sql("SELECT count(*) FROM gatherings WHERE room_id = :roomId")
                        .param("roomId", roomId)
                        .query(Integer.class)
                        .single()
                == 0;

        UUID id = UuidV7.generate();
        try {
            jdbc.sql("""
                            INSERT INTO gatherings (id, room_id, name, status, limit_exempt, started_at, photo_count)
                            VALUES (:id, :roomId, :name, 'open', :limitExempt, :now, 0)
                            """)
                    .param("id", id)
                    .param("roomId", roomId)
                    .param("name", gatheringName)
                    .param("limitExempt", isFirst)
                    .param("now", Db.ts(now))
                    .update();
        } catch (DuplicateKeyException e) {
            // Backstop: the partial unique index (one open gathering per room).
            throw alreadyOpen();
        }
        return find(id);
    }

    /**
     * Any room member may end the gathering, except a prepaid room's event gathering, which
     * ends with the upload period. Ending an already closed gathering returns it unchanged.
     */
    @Transactional
    public GatheringResponse end(UUID userId, UUID gatheringId) {
        GatheringResponse gathering = find(gatheringId);
        roomService.requireMember(gathering.roomId(), userId);
        if (gathering.status().equals("open") && isEvent(gatheringId)) {
            throw new ApiException(
                    ErrorCode.PREPAID_GATHERING_FIXED, "선결제 방의 모임은 올리기 기간이 끝나면 닫혀요.");
        }
        jdbc.sql("UPDATE gatherings SET status = 'closed', ended_at = :now WHERE id = :id AND status = 'open'")
                .param("now", Db.ts(Db.now()))
                .param("id", gatheringId)
                .update();
        return find(gatheringId);
    }

    /** The gathering with its limit state, counted by the server. */
    @Transactional(readOnly = true)
    public GatheringDetailResponse detail(UUID userId, UUID gatheringId) {
        GatheringResponse gathering = find(gatheringId);
        roomService.requireMember(gathering.roomId(), userId);

        boolean limitExempt = jdbc.sql("SELECT limit_exempt FROM gatherings WHERE id = :id")
                .param("id", gatheringId)
                .query(Boolean.class)
                .single();
        int lockedCount = jdbc.sql("""
                        SELECT count(*) FROM photos
                         WHERE gathering_id = :id AND status = 'ready' AND locked
                        """)
                .param("id", gatheringId)
                .query(Integer.class)
                .single();
        int readyCount = jdbc.sql("SELECT count(*) FROM photos WHERE gathering_id = :id AND status = 'ready'")
                .param("id", gatheringId)
                .query(Integer.class)
                .single();
        // Same grouping and block filter as the album listing.
        List<GatheringDetailResponse.UploaderCount> uploaderCounts = jdbc.sql("""
                        SELECT p.uploader_id, u.nickname, u.profile_color, count(*) AS photo_count
                          FROM photos p
                          JOIN users u ON u.id = p.uploader_id
                         WHERE p.gathering_id = :id AND p.status = 'ready'
                           AND NOT EXISTS (SELECT 1 FROM blocks b
                                            WHERE b.blocker_id = :viewerId AND b.blocked_id = p.uploader_id)
                         GROUP BY p.uploader_id, u.nickname, u.profile_color
                         ORDER BY photo_count DESC, p.uploader_id
                        """)
                .param("id", gatheringId)
                .param("viewerId", userId)
                .query((rs, n) -> new GatheringDetailResponse.UploaderCount(
                        Db.uuid(rs, "uploader_id"),
                        rs.getString("nickname"),
                        rs.getString("profile_color"),
                        rs.getInt("photo_count")))
                .list();
        RoomPlans.Terms terms = plans.terms(gathering.roomId());
        boolean limitApplies = terms.free() && !limitExempt;
        Instant importDeadline = null;
        if (gathering.endedAt() != null) {
            if (terms.prepaid()) {
                // Only the event gathering takes uploads in a prepaid room.
                importDeadline = isEvent(gatheringId) ? terms.uploadUntil() : gathering.endedAt();
            } else {
                importDeadline = gathering.endedAt().plus(importWindow);
            }
        }
        return new GatheringDetailResponse(
                gathering.id(),
                gathering.roomId(),
                gathering.number(),
                gathering.name(),
                gathering.status(),
                gathering.startedAt(),
                gathering.endedAt(),
                readyCount,
                limitApplies ? freeLimit : null,
                limitApplies ? limitWarningAt : null,
                readyCount - lockedCount,
                lockedCount,
                limitExempt,
                importDeadline,
                uploaderCounts);
    }

    @Transactional(readOnly = true)
    public List<GatheringResponse> list(UUID userId, UUID roomId) {
        roomService.requireMember(roomId, userId);
        return jdbc.sql(GatheringResponse.SELECT + " WHERE g.room_id = :roomId ORDER BY g.started_at DESC, g.id DESC")
                .param("roomId", roomId)
                .query(GatheringResponse::fromRow)
                .list();
    }

    /**
     * Closes open gatherings with no activity for the configured duration.
     * Activity is the last photo, or the start when no photo was taken.
     *
     * @return number of gatherings closed
     */
    @Transactional
    public int closeInactive(Instant now) {
        return jdbc.sql("""
                        UPDATE gatherings
                           SET status = 'closed', ended_at = :now
                         WHERE status = 'open' AND NOT is_event
                           AND COALESCE(last_photo_at, started_at) < :cutoff
                        """)
                .param("now", Db.ts(now))
                .param("cutoff", Db.ts(now.minus(autoCloseAfter)))
                .update();
    }

    /**
     * Closes the event gatherings of prepaid rooms whose upload period is over.
     *
     * @return number of gatherings closed
     */
    @Transactional
    public int closeFinishedEvents(Instant now) {
        return jdbc.sql("""
                        UPDATE gatherings g
                           SET status = 'closed', ended_at = :now
                          FROM rooms r
                         WHERE r.id = g.room_id AND g.is_event AND g.status = 'open'
                           AND r.upload_until <= :now
                        """)
                .param("now", Db.ts(now))
                .update();
    }

    private boolean isEvent(UUID gatheringId) {
        return jdbc.sql("SELECT is_event FROM gatherings WHERE id = :id")
                .param("id", gatheringId)
                .query(Boolean.class)
                .single();
    }

    private GatheringResponse find(UUID gatheringId) {
        return jdbc.sql(GatheringResponse.SELECT + " WHERE g.id = :id")
                .param("id", gatheringId)
                .query(GatheringResponse::fromRow)
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "모임을 찾을 수 없어요."));
    }

    /**
     * "3번째 모임": the gathering's place among the room's gatherings, the same value as the
     * number field. The app shows the date beside it, so the name does not repeat the date.
     */
    private String defaultName(UUID roomId) {
        int earlier = jdbc.sql("SELECT count(*) FROM gatherings WHERE room_id = :roomId")
                .param("roomId", roomId)
                .query(Integer.class)
                .single();
        return (earlier + 1) + "번째 모임";
    }

    private static ApiException alreadyOpen() {
        return new ApiException(ErrorCode.GATHERING_ALREADY_OPEN, "이미 진행 중인 모임이 있어요.");
    }
}
