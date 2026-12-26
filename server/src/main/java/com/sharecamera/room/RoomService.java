package com.sharecamera.room;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.gathering.GatheringResponse;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.user.UserService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoomService {

    private static final int NAME_MAX_LENGTH = 30;

    private static final String ROOM_SELECT = """
            SELECT r.id, r.name, r.plan, r.prepaid_tier, r.created_at,
                   (SELECT count(*) FROM room_members m
                     WHERE m.room_id = r.id AND m.left_at IS NULL) AS member_count,
                   (SELECT g.id FROM gatherings g
                     WHERE g.room_id = r.id AND g.status = 'open') AS open_gathering_id
              FROM rooms r
            """;

    private final JdbcClient jdbc;
    private final UserService userService;
    private final RoomPlans plans;
    private final AppProperties.Limit limits;
    private final AppProperties.Prepaid prepaidConfig;
    private final Duration grace;

    public RoomService(JdbcClient jdbc, UserService userService, RoomPlans plans, AppProperties properties) {
        this.jdbc = jdbc;
        this.userService = userService;
        this.plans = plans;
        this.limits = properties.limit();
        this.prepaidConfig = properties.prepaid();
        this.grace = properties.subscription().grace();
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
                        INSERT INTO rooms (id, name, created_by, created_at)
                        VALUES (:id, :name, :userId, :now)
                        """)
                .param("id", roomId)
                .param("name", roomName)
                .param("userId", userId)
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
                .query(this::mapRoom)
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

        RoomPlans.Terms terms = plans.terms(roomId);
        boolean createdByMe = isCreator(roomId, userId);
        boolean free = terms.free();
        Instant coverageEndedAt = terms.coverageEndedAt();
        return new RoomDetailResponse(
                room.id(),
                room.name(),
                room.memberCount(),
                room.maxMembers(),
                room.openGatheringId(),
                room.createdAt(),
                room.plan(),
                members,
                openGathering,
                lockedPhotos(roomId),
                photoDeletion(roomId, terms),
                (int) (terms.prepaid() ? prepaidConfig.deletionNotice() : limits.deletionNotice()).toDays(),
                createdByMe,
                createdByMe && free,
                createdByMe && free,
                terms.prepaid() ? prepaid(roomId, userId, terms, createdByMe) : null,
                room.plan().equals(RoomPlans.SUBSCRIPTION) ? subscription(roomId, userId) : null,
                coverageEndedAt,
                coverageEndedAt == null ? null : coverageEndedAt.plus(grace));
    }

    private RoomDetailResponse.Prepaid prepaid(
            UUID roomId, UUID userId, RoomPlans.Terms terms, boolean createdByMe) {
        UUID eventGatheringId = jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId AND is_event")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .single();
        int photoCount = jdbc.sql("SELECT count(*) FROM photos WHERE room_id = :roomId AND status = 'ready'")
                .param("roomId", roomId)
                .query(Integer.class)
                .single();
        int myPhotoCount = jdbc.sql("""
                        SELECT count(*) FROM photos
                         WHERE room_id = :roomId AND uploader_id = :userId AND status = 'ready'
                        """)
                .param("roomId", roomId)
                .param("userId", userId)
                .query(Integer.class)
                .single();
        return new RoomDetailResponse.Prepaid(
                terms.prepaidTier(),
                terms.eventDate(),
                terms.uploadFrom(),
                terms.uploadUntil(),
                terms.keepUntil(),
                eventGatheringId,
                createdByMe && RoomPlans.today(Db.now()).isBefore(terms.eventDate()),
                photoCount,
                prepaidConfig.maxPhotos(),
                myPhotoCount,
                prepaidConfig.maxPhotosPerUploader());
    }

    private RoomDetailResponse.Subscription subscription(UUID roomId, UUID userId) {
        return jdbc.sql("""
                        SELECT payer_id, current_period_end, cancel_requested_at FROM subscriptions
                         WHERE room_id = :roomId AND status = 'active'
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new RoomDetailResponse.Subscription(
                        Db.instant(rs, "current_period_end"),
                        Db.instant(rs, "cancel_requested_at"),
                        userId.equals(Db.uuid(rs, "payer_id"))))
                .single();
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
     * The same rules as the daily retention jobs. Free room: a gathering's photos are due the
     * retention after it ended, but not before the grace after the room's subscription ended
     * nor before the removal date of a locked photo in it.
     * Prepaid room: everything at keep_until.
     */
    private RoomDetailResponse.PhotoDeletion photoDeletion(UUID roomId, RoomPlans.Terms terms) {
        if (terms.plan().equals(RoomPlans.SUBSCRIPTION)) {
            return null;
        }
        if (terms.prepaid()) {
            int ready = jdbc.sql("SELECT count(*) FROM photos WHERE room_id = :roomId AND status = 'ready'")
                    .param("roomId", roomId)
                    .query(Integer.class)
                    .single();
            return ready == 0 ? null : new RoomDetailResponse.PhotoDeletion(terms.keepUntil(), ready);
        }
        Instant coverageEndedAt = terms.coverageEndedAt();
        record Ended(Instant endedAt, int photoCount, Instant lockedUntil) {}
        List<Ended> gatherings = jdbc.sql("""
                        SELECT g.ended_at, count(*) AS photo_count,
                               max(p.lock_expires_at) FILTER (WHERE p.locked) AS locked_until
                          FROM gatherings g
                          JOIN photos p ON p.gathering_id = g.id AND p.status = 'ready'
                         WHERE g.room_id = :roomId AND g.status = 'closed'
                         GROUP BY g.id
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new Ended(
                        Db.instant(rs, "ended_at"), rs.getInt("photo_count"), Db.instant(rs, "locked_until")))
                .list();
        Instant first = null;
        int count = 0;
        for (Ended gathering : gatherings) {
            Instant due = gathering.endedAt().plus(limits.freeRetention());
            if (coverageEndedAt != null && coverageEndedAt.plus(grace).isAfter(due)) {
                due = coverageEndedAt.plus(grace);
            }
            if (gathering.lockedUntil() != null && gathering.lockedUntil().isAfter(due)) {
                due = gathering.lockedUntil();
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
        if (plans.terms(roomId).prepaid() && !isCreator(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "선결제 방의 이름은 방 만든 사람만 바꿀 수 있어요.");
        }
        jdbc.sql("UPDATE rooms SET name = :name WHERE id = :id")
                .param("name", requireRoomName(name))
                .param("id", roomId)
                .update();
        return getRoom(roomId);
    }

    /**
     * Leaving keeps the row and records left_at (CLAUDE.md "방 나가기"). The room's plan stays,
     * also when the one who pays leaves.
     */
    @Transactional
    public void leave(UUID userId, UUID roomId) {
        requireMember(roomId, userId);
        jdbc.sql("""
                        UPDATE room_members SET left_at = :now
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                        """)
                .param("now", Db.ts(Db.now()))
                .param("roomId", roomId)
                .param("userId", userId)
                .update();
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

    public boolean isCreator(UUID roomId, UUID userId) {
        return jdbc.sql("SELECT count(*) FROM rooms WHERE id = :roomId AND created_by = :userId")
                        .param("roomId", roomId)
                        .param("userId", userId)
                        .query(Integer.class)
                        .single()
                > 0;
    }

    public RoomResponse getRoom(UUID roomId) {
        return jdbc.sql(ROOM_SELECT + " WHERE r.id = :id AND r.deleted_at IS NULL")
                .param("id", roomId)
                .query(this::mapRoom)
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

    private RoomResponse mapRoom(ResultSet rs, int rowNum) throws SQLException {
        String plan = rs.getString("plan");
        return new RoomResponse(
                Db.uuid(rs, "id"),
                rs.getString("name"),
                rs.getInt("member_count"),
                plans.memberCap(plan, rs.getString("prepaid_tier")),
                Db.uuid(rs, "open_gathering_id"),
                Db.instant(rs, "created_at"),
                plan);
    }
}
