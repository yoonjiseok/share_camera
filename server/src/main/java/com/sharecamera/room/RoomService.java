package com.sharecamera.room;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.gathering.GatheringResponse;
import com.sharecamera.subscription.RoomCoverage;
import com.sharecamera.user.UserService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoomService {

    private static final int NAME_MAX_LENGTH = 30;

    private static final String ROOM_SELECT = """
            SELECT r.id, r.name, r.max_members, r.created_at,
                   (SELECT count(*) FROM room_members m
                     WHERE m.room_id = r.id AND m.left_at IS NULL) AS member_count,
                   (SELECT g.id FROM gatherings g
                     WHERE g.room_id = r.id AND g.status = 'open') AS open_gathering_id,
                   %s AS subscribed
              FROM rooms r
            """.formatted(RoomCoverage.SUBSCRIBED_SQL.formatted("r.id"));

    private final JdbcClient jdbc;
    private final UserService userService;
    private final RoomCoverage coverage;
    private final int maxMembers;
    private final Duration freeRetention;
    private final Duration grace;
    private final int deletionNoticeDays;

    public RoomService(JdbcClient jdbc, UserService userService, RoomCoverage coverage, AppProperties properties) {
        this.jdbc = jdbc;
        this.userService = userService;
        this.coverage = coverage;
        this.maxMembers = properties.room().maxMembers();
        this.freeRetention = properties.limit().freeRetention();
        this.grace = properties.subscription().grace();
        this.deletionNoticeDays = (int) properties.limit().deletionNotice().toDays();
    }

    @Transactional
    public RoomResponse create(UUID userId, String name) {
        userService.requireAgeConfirmed(userId);
        if (!userService.get(userId).kakaoLinked()) {
            throw new ApiException(ErrorCode.KAKAO_REQUIRED, "방을 만들려면 카카오 계정을 연결해 주세요.");
        }
        String roomName = requireRoomName(name);

        UUID roomId = UuidV7.generate();
        OffsetDateTime now = Db.ts(Db.now());
        jdbc.sql("""
                        INSERT INTO rooms (id, name, created_by, max_members, created_at)
                        VALUES (:id, :name, :userId, :maxMembers, :now)
                        """)
                .param("id", roomId)
                .param("name", roomName)
                .param("userId", userId)
                .param("maxMembers", maxMembers)
                .param("now", now)
                .update();
        jdbc.sql("INSERT INTO room_members (room_id, user_id, joined_at) VALUES (:roomId, :userId, :now)")
                .param("roomId", roomId)
                .param("userId", userId)
                .param("now", now)
                .update();
        return getRoom(roomId);
    }

    /** Rooms the user is currently a member of, newest first. */
    @Transactional(readOnly = true)
    public List<RoomResponse> list(UUID userId) {
        return jdbc.sql(ROOM_SELECT + """
                          JOIN room_members me
                            ON me.room_id = r.id AND me.user_id = :userId AND me.left_at IS NULL
                         WHERE r.deleted_at IS NULL
                         ORDER BY r.created_at DESC, r.id DESC
                        """)
                .param("userId", userId)
                .query(RoomService::mapRoom)
                .list();
    }

    @Transactional(readOnly = true)
    public RoomDetailResponse detail(UUID userId, UUID roomId) {
        requireMember(roomId, userId);
        RoomResponse room = getRoom(roomId);

        List<RoomDetailResponse.Member> members = jdbc.sql("""
                        SELECT u.id, u.nickname, u.profile_color, m.joined_at
                          FROM room_members m
                          JOIN users u ON u.id = m.user_id
                         WHERE m.room_id = :roomId AND m.left_at IS NULL
                         ORDER BY m.joined_at, u.id
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new RoomDetailResponse.Member(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        rs.getString("profile_color"),
                        Db.instant(rs, "joined_at")))
                .list();

        GatheringResponse openGathering = jdbc.sql(
                        GatheringResponse.SELECT + " WHERE g.room_id = :roomId AND g.status = 'open'")
                .param("roomId", roomId)
                .query(GatheringResponse::fromRow)
                .optional()
                .orElse(null);

        return RoomDetailResponse.of(
                room,
                members,
                openGathering,
                lockedPhotos(roomId),
                room.subscribed() ? null : photoDeletion(roomId),
                deletionNoticeDays);
    }

    private RoomDetailResponse.LockedPhotos lockedPhotos(UUID roomId) {
        return jdbc.sql("""
                        SELECT count(*) AS photo_count, min(lock_expires_at) AS expires_at FROM photos
                         WHERE room_id = :roomId AND locked AND status = 'ready'
                        HAVING count(*) > 0
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new RoomDetailResponse.LockedPhotos(
                        rs.getInt("photo_count"), Db.instant(rs, "expires_at")))
                .optional()
                .orElse(null);
    }

    /**
     * The same rule as the daily free-retention job: a gathering's photos are due the retention
     * after it ended, but not before the grace after the room's coverage ended.
     */
    private RoomDetailResponse.PhotoDeletion photoDeletion(UUID roomId) {
        Instant coverageEndedAt = jdbc.sql("SELECT coverage_ended_at FROM rooms WHERE id = :id")
                .param("id", roomId)
                .query((rs, n) -> Optional.ofNullable(Db.instant(rs, "coverage_ended_at")))
                .single()
                .orElse(null);
        record Ended(Instant endedAt, int photoCount) {}
        List<Ended> gatherings = jdbc.sql("""
                        SELECT g.ended_at, count(*) AS photo_count FROM gatherings g
                          JOIN photos p ON p.gathering_id = g.id AND p.status = 'ready'
                         WHERE g.room_id = :roomId AND g.status = 'closed'
                         GROUP BY g.id
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new Ended(Db.instant(rs, "ended_at"), rs.getInt("photo_count")))
                .list();
        Instant first = null;
        int count = 0;
        for (Ended gathering : gatherings) {
            Instant due = gathering.endedAt().plus(freeRetention);
            if (coverageEndedAt != null && coverageEndedAt.plus(grace).isAfter(due)) {
                due = coverageEndedAt.plus(grace);
            }
            if (first == null || due.isBefore(first)) {
                first = due;
                count = gathering.photoCount();
            } else if (due.equals(first)) {
                count += gathering.photoCount();
            }
        }
        return first == null ? null : new RoomDetailResponse.PhotoDeletion(first, count);
    }

    @Transactional
    public RoomResponse rename(UUID userId, UUID roomId, String name) {
        requireMember(roomId, userId);
        jdbc.sql("UPDATE rooms SET name = :name WHERE id = :id")
                .param("name", requireRoomName(name))
                .param("id", roomId)
                .update();
        return getRoom(roomId);
    }

    /**
     * Leaving keeps the row and records left_at (CLAUDE.md "방 나가기"). When the leaver was the
     * room's last subscriber, the room stops being a subscribed room ("구독자가 방을 나감").
     */
    @Transactional
    public void leave(UUID userId, UUID roomId) {
        requireMember(roomId, userId);
        Instant now = Db.now();
        jdbc.sql("""
                        UPDATE room_members SET left_at = :now
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                        """)
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .param("userId", userId)
                .update();
        if (coverage.hasActiveSubscription(userId)) {
            coverage.endedUnlessStillSubscribed(roomId, now);
        }
    }

    /** NOT_FOUND when the room does not exist, FORBIDDEN when the user is not a current member. */
    public void requireMember(UUID roomId, UUID userId) {
        boolean roomExists = jdbc.sql("SELECT count(*) FROM rooms WHERE id = :id AND deleted_at IS NULL")
                        .param("id", roomId)
                        .query(Integer.class)
                        .single()
                > 0;
        if (!roomExists) {
            throw roomNotFound();
        }
        if (!isMember(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "이 방의 멤버만 볼 수 있어요.");
        }
    }

    public boolean isMember(UUID roomId, UUID userId) {
        return jdbc.sql("""
                        SELECT count(*) FROM room_members
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                        """)
                        .param("roomId", roomId)
                        .param("userId", userId)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    public RoomResponse getRoom(UUID roomId) {
        return jdbc.sql(ROOM_SELECT + " WHERE r.id = :id AND r.deleted_at IS NULL")
                .param("id", roomId)
                .query(RoomService::mapRoom)
                .optional()
                .orElseThrow(RoomService::roomNotFound);
    }

    /**
     * Takes a row lock on the room for the rest of the current transaction.
     * Used to serialize joins (max members) and gathering starts within one room.
     *
     * @return false when the room does not exist
     */
    public boolean lockRoom(UUID roomId) {
        return !jdbc.sql("SELECT id FROM rooms WHERE id = :id AND deleted_at IS NULL FOR UPDATE")
                .param("id", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list()
                .isEmpty();
    }

    private static String requireRoomName(String name) {
        return Texts.requireName(name, NAME_MAX_LENGTH, "방 이름은 1~" + NAME_MAX_LENGTH + "자로 입력해 주세요.");
    }

    private static ApiException roomNotFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "방을 찾을 수 없어요.");
    }

    private static RoomResponse mapRoom(ResultSet rs, int rowNum) throws SQLException {
        return new RoomResponse(
                Db.uuid(rs, "id"),
                rs.getString("name"),
                rs.getInt("member_count"),
                rs.getInt("max_members"),
                Db.uuid(rs, "open_gathering_id"),
                Db.instant(rs, "created_at"),
                rs.getBoolean("subscribed"));
    }
}
