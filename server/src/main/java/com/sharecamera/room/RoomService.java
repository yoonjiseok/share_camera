package com.sharecamera.room;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.Texts;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.gathering.GatheringResponse;
import com.sharecamera.gathering.GatheringStarts;
import com.sharecamera.payment.Payments;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.plan.VideoCaps;
import com.sharecamera.user.UserService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoomService {

    private static final int NAME_MAX_LENGTH = 30;
    private static final int SEARCH_MAX_LENGTH = 20;
    private static final int DEFAULT_PAGE_SIZE = 50;
    private static final int MAX_PAGE_SIZE = 100;
    private static final String SORT_JOINED = "joined";
    private static final String SORT_PHOTOS = "photos";

    /** Current members with their photo count in the room (ready photos, locked ones included). */
    private static final String MEMBER_SELECT = """
            SELECT * FROM (
                SELECT u.id, u.nickname, u.profile_color, m.joined_at, r.created_by = u.id AS is_creator,
                       COALESCE(c.photo_count, 0) AS photo_count
                  FROM room_members m
                  JOIN users u ON u.id = m.user_id
                  JOIN rooms r ON r.id = m.room_id
                  LEFT JOIN (SELECT uploader_id, count(*) AS photo_count FROM photos
                              WHERE room_id = :roomId AND status = 'ready'
                              GROUP BY uploader_id) c ON c.uploader_id = u.id
                 WHERE m.room_id = :roomId AND m.left_at IS NULL) member
            """;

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
    private final PhotoRemover photoRemover;
    private final RoomPlans plans;
    private final GatheringStarts gatheringStarts;
    private final Payments payments;
    private final AppProperties.Limit limits;
    private final AppProperties.Prepaid prepaidConfig;
    private final Duration grace;
    private final int memberPreviewSize;
    private final VideoCaps videoCaps;
    private final AppProperties.Video videoConfig;

    public RoomService(
            PhotoRemover photoRemover,
            JdbcClient jdbc,
            UserService userService,
            RoomPlans plans,
            GatheringStarts gatheringStarts,
            Payments payments,
            VideoCaps videoCaps,
            AppProperties properties) {
        this.payments = payments;
        this.videoCaps = videoCaps;
        this.videoConfig = properties.video();
        this.gatheringStarts = gatheringStarts;
        this.jdbc = jdbc;
        this.userService = userService;
        this.photoRemover = photoRemover;
        this.plans = plans;
        this.limits = properties.limit();
        this.prepaidConfig = properties.prepaid();
        this.grace = properties.subscription().grace();
        this.memberPreviewSize = properties.room().memberPreviewSize();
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

        List<RoomDetailResponse.Member> memberPreview = jdbc.sql(
                        MEMBER_SELECT + " ORDER BY joined_at, id LIMIT :limit")
                .param("roomId", roomId)
                .param("limit", memberPreviewSize)
                .query(RoomService::mapMember)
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
        // The same checks, in the same order, as starting a gathering.
        ErrorCode startBlock = null;
        Instant nextStartAt = null;
        if (terms.prepaid()) {
            startBlock = ErrorCode.PREPAID_GATHERING_FIXED;
        } else if (openGathering != null) {
            startBlock = ErrorCode.GATHERING_ALREADY_OPEN;
        } else if (free) {
            nextStartAt = gatheringStarts.blockedUntil(roomId);
            startBlock = nextStartAt == null ? null : ErrorCode.FREE_ROOM_DAILY_LIMIT;
        }
        return new RoomDetailResponse(
                room.id(),
                room.name(),
                room.memberCount(),
                room.maxMembers(),
                room.openGatheringId(),
                room.createdAt(),
                room.plan(),
                memberPreview,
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
                coverageEndedAt == null ? null : coverageEndedAt.plus(grace),
                createdByMe && inviteLinkPredatesKick(roomId),
                startBlock == null,
                startBlock == null ? null : startBlock.name(),
                nextStartAt,
                payments.inForce(roomId, Db.now())
                        .filter(found -> found.payerId().equals(userId))
                        .map(Payments.Owned::payment)
                        .orElse(null),
                video(roomId, userId, terms));
    }

    /**
     * Current members, a page at a time.
     *
     * @param query part of a nickname, case ignored; null or blank for everyone
     * @param sort "joined" (earliest first, default) or "photos" (most first)
     */
    @Transactional(readOnly = true)
    public MemberPage members(
            UUID userId, UUID roomId, String query, String sort, String cursor, Integer limit) {
        requireMember(roomId, userId);
        String order = sort == null || sort.isBlank() ? SORT_JOINED : sort;
        if (!order.equals(SORT_JOINED) && !order.equals(SORT_PHOTOS)) {
            throw new ApiException(ErrorCode.VALIDATION, "정렬 방식이 올바르지 않아요.");
        }
        boolean byPhotos = order.equals(SORT_PHOTOS);
        int pageSize = limit == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(limit, MAX_PAGE_SIZE));

        StringBuilder sql = new StringBuilder(MEMBER_SELECT).append(" WHERE true");
        Map<String, Object> params = new HashMap<>();
        params.put("roomId", roomId);
        params.put("limit", pageSize + 1);
        if (query != null && !query.isBlank()) {
            sql.append(" AND strpos(lower(nickname), lower(:query)) > 0");
            params.put(
                    "query",
                    Texts.requireText(query, SEARCH_MAX_LENGTH, "검색어는 " + SEARCH_MAX_LENGTH + "자까지예요."));
        }
        if (cursor != null && !cursor.isBlank()) {
            MemberCursor after = MemberCursor.decode(cursor, order);
            String later = "(joined_at, id) > (CAST(:cursorAt AS timestamptz), CAST(:cursorId AS uuid))";
            if (byPhotos) {
                sql.append(" AND (photo_count < :cursorCount OR (photo_count = :cursorCount AND " + later + "))");
                params.put("cursorCount", after.photoCount());
            } else {
                sql.append(" AND " + later);
            }
            params.put("cursorAt", Db.ts(after.joinedAt()));
            params.put("cursorId", after.id());
        }
        sql.append(byPhotos ? " ORDER BY photo_count DESC, joined_at, id" : " ORDER BY joined_at, id");
        sql.append(" LIMIT :limit");

        List<RoomDetailResponse.Member> members =
                new ArrayList<>(jdbc.sql(sql.toString()).params(params).query(RoomService::mapMember).list());
        String nextCursor = null;
        if (members.size() > pageSize) {
            members = members.subList(0, pageSize);
            RoomDetailResponse.Member last = members.get(pageSize - 1);
            nextCursor = new MemberCursor(last.photoCount(), last.joinedAt(), last.userId()).encode(order);
        }
        return new MemberPage(members, nextCursor);
    }

    /** Whether someone is kept out who was kicked after the room's usable link was made. */
    public boolean inviteLinkPredatesKick(UUID roomId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM invites i
                                         JOIN room_members m ON m.room_id = i.room_id AND m.kicked_at >= i.created_at
                                        WHERE i.room_id = :roomId AND i.revoked_at IS NULL AND i.expires_at > :now)
                        """)
                .param("roomId", roomId)
                .param("now", Db.ts(Db.now()))
                .query(Boolean.class)
                .single();
    }

    private static RoomDetailResponse.Member mapMember(ResultSet rs, int rowNum) throws SQLException {
        return new RoomDetailResponse.Member(
                Db.uuid(rs, "id"),
                rs.getString("nickname"),
                rs.getString("profile_color"),
                Db.instant(rs, "joined_at"),
                rs.getInt("photo_count"),
                rs.getBoolean("is_creator"));
    }

    private RoomDetailResponse.Video video(UUID roomId, UUID userId, RoomPlans.Terms terms) {
        boolean allowed = terms.prepaid();
        VideoCaps.Usage usage = allowed ? videoCaps.usage(roomId, userId, null, true) : new VideoCaps.Usage(0, 0);
        return new RoomDetailResponse.Video(
                allowed,
                videoConfig.maxDuration().toSeconds(),
                videoConfig.maxBytes(),
                videoConfig.perUploader(),
                usage.mine(),
                allowed ? videoCaps.roomBytesLimit(terms.prepaidTier()) : 0,
                usage.roomBytes(),
                videoConfig.partSize());
    }

    private RoomDetailResponse.Prepaid prepaid(
            UUID roomId, UUID userId, RoomPlans.Terms terms, boolean createdByMe) {
        UUID eventGatheringId = jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId AND is_event")
                .param("roomId", roomId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .single();
        // Out of the photo caps: videos have their own.
        int photoCount = jdbc.sql("""
                        SELECT count(*) FROM photos
                         WHERE room_id = :roomId AND status = 'ready' AND media_type = 'photo'
                        """)
                .param("roomId", roomId)
                .query(Integer.class)
                .single();
        int myPhotoCount = jdbc.sql("""
                        SELECT count(*) FROM photos
                         WHERE room_id = :roomId AND uploader_id = :userId AND status = 'ready'
                           AND media_type = 'photo'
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
                createdByMe && !plans.eventHasPhotos(roomId),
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
     * retention after it ended, but not before the grace after the room's subscription ended,
     * the end of the grace of its first refund, nor the removal date of a locked photo in it.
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
        Instant refundGraceUntil = terms.refundGraceUntil();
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
            // A grace that is over is before the next daily run either way.
            if (refundGraceUntil != null
                    && refundGraceUntil.isAfter(Db.now())
                    && refundGraceUntil.isAfter(due)) {
                due = refundGraceUntil;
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
     * also when the one who pays leaves. Uploads not completed are taken out; photos stay.
     */
    @Transactional
    public void leave(UUID userId, UUID roomId) {
        // User, room, membership, gathering: the order everywhere. A completion holds the room
        // lock too: either its photo is ready before this, or it sees the leave.
        userService.lockActive(userId);
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", roomId)
                .query()
                .listOfRows();
        requireMember(roomId, userId);
        jdbc.sql("""
                        UPDATE room_members SET left_at = :now
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                        """)
                .param("now", Db.ts(Db.now()))
                .param("roomId", roomId)
                .param("userId", userId)
                .update();
        photoRemover.removeUnfinishedOfLeaver(userId, roomId, Db.now());
    }

    /**
     * NOT_FOUND when the room does not exist, FORBIDDEN when the user is not a current member,
     * ROOM_DELETED for a member of a deleted room. Deleting keeps the memberships, so "member"
     * means a member when it was deleted, and nobody else learns that it was.
     */
    public void requireMember(UUID roomId, UUID userId) {
        boolean deleted = isDeleted(roomId).orElseThrow(RoomService::roomNotFound);
        if (!isMember(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "이 방의 멤버만 볼 수 있어요.");
        }
        if (deleted) {
            throw roomDeleted();
        }
    }

    /**
     * For lookups that answer "not found" for a removed photo before they ask about the room:
     * a member of a deleted room is told the room is gone; nobody else is told anything.
     */
    public void requireNotDeleted(UUID roomId, UUID userId) {
        if (isDeleted(roomId).orElse(false) && isMember(roomId, userId)) {
            throw roomDeleted();
        }
    }

    /**
     * Holds off a deletion of the room until the caller's transaction ends, without standing in
     * the way of anything else; then ask {@link #requireMember}. Taken after the user row.
     */
    public void holdRoom(UUID roomId) {
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR KEY SHARE")
                .param("id", roomId)
                .query()
                .listOfRows();
    }

    private Optional<Boolean> isDeleted(UUID roomId) {
        return jdbc.sql("SELECT deleted_at IS NOT NULL FROM rooms WHERE id = :id")
                .param("id", roomId)
                .query(Boolean.class)
                .optional();
    }

    /** Only the room's creator, and only while a member, moderates the room. */
    public void requireModerator(UUID roomId, UUID userId) {
        requireMember(roomId, userId);
        if (!isCreator(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "방을 만든 사람만 할 수 있어요.");
        }
    }

    /**
     * Holds off a kick (or a leave) of this member until the caller's transaction ends, and
     * refuses someone who is no member any more.
     */
    public void lockMembership(UUID roomId, UUID userId) {
        boolean member = !jdbc.sql("""
                        SELECT user_id FROM room_members
                         WHERE room_id = :roomId AND user_id = :userId AND left_at IS NULL
                           FOR SHARE
                        """)
                .param("roomId", roomId)
                .param("userId", userId)
                .query()
                .listOfRows()
                .isEmpty();
        if (!member) {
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

    static ApiException roomDeleted() {
        return new ApiException(ErrorCode.ROOM_DELETED, "방 만든 사람이 지운 방이에요.");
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

    /** Position in a member list: the sort keys of the last member of the previous page. */
    private record MemberCursor(int photoCount, Instant joinedAt, UUID id) {

        String encode(String sort) {
            String raw = sort + "|" + photoCount + "|" + joinedAt + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }

        static MemberCursor decode(String cursor, String sort) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|");
                if (parts.length != 4 || !parts[0].equals(sort)) {
                    throw new IllegalArgumentException("unexpected cursor shape");
                }
                return new MemberCursor(Integer.parseInt(parts[1]), Instant.parse(parts[2]), UUID.fromString(parts[3]));
            } catch (RuntimeException e) {
                throw new ApiException(ErrorCode.VALIDATION, "요청 형식이 올바르지 않아요.");
            }
        }
    }
}
