package com.sharecamera.invite;

import com.sharecamera.auth.PinService;
import com.sharecamera.auth.SessionService;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.plan.RoomPlans;
import com.sharecamera.room.RoomResponse;
import com.sharecamera.room.RoomService;
import com.sharecamera.user.UserResponse;
import com.sharecamera.user.UserService;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class InviteService {

    public record InviteResponse(String code, String url, Instant expiresAt) {}

    /** Name and count are null when the link is not usable any more. */
    public record InvitePreviewResponse(String roomName, Integer memberCount, boolean valid) {}

    public record Joined(SessionService.Session session, UserResponse user, RoomResponse room) {}

    private record InviteRow(UUID roomId, Instant expiresAt, boolean revoked) {
        boolean usableAt(Instant now) {
            return !revoked && expiresAt.isAfter(now);
        }
    }

    // No look-alike characters (0/O, 1/l/I) since codes may be read off a screen.
    private static final String CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";
    private static final int CODE_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final RoomService roomService;
    private final RoomPlans plans;
    private final AppProperties.Invite config;
    private final UserService userService;
    private final SessionService sessions;
    private final PinService pins;
    private final TransactionTemplate tx;

    public InviteService(
            JdbcClient jdbc,
            RoomService roomService,
            RoomPlans plans,
            UserService userService,
            SessionService sessions,
            PinService pins,
            TransactionTemplate tx,
            AppProperties properties) {
        this.tx = tx;
        this.pins = pins;
        this.userService = userService;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.roomService = roomService;
        this.plans = plans;
        this.config = properties.invite();
    }

    /** Returns the room's usable invite, creating one if there is none. Never revokes. */
    @Transactional
    public InviteResponse current(UUID userId, UUID roomId) {
        // Row lock so two members opening the invite screen together do not create two invites.
        // Membership is asked under it: someone kicked meanwhile gets no link.
        roomService.lockRoom(roomId);
        roomService.requireMember(roomId, userId);

        Optional<InviteResponse> existing = jdbc.sql("""
                        SELECT code, expires_at FROM invites
                         WHERE room_id = :roomId AND revoked_at IS NULL AND expires_at > :now
                         ORDER BY created_at DESC LIMIT 1
                        """)
                .param("roomId", roomId)
                .param("now", Db.ts(Db.now()))
                .query((rs, n) -> {
                    String code = rs.getString("code");
                    return new InviteResponse(code, inviteUrl(code), Db.instant(rs, "expires_at"));
                })
                .optional();
        return existing.orElseGet(() -> replaceLink(roomId));
    }

    /**
     * Revokes the room's previous active invite and creates a new one. A prepaid room's link
     * lasts until the upload period ends, none is made after that, and only the room's creator
     * may replace it: guests of an event must not be able to shut the others out.
     */
    @Transactional
    public InviteResponse create(UUID userId, UUID roomId) {
        // The room lock keeps a change of plan or event date from missing the new link, and a
        // kicked member from replacing the link the creator makes next.
        roomService.lockRoom(roomId);
        roomService.requireMember(roomId, userId);
        if (plans.terms(roomId).prepaid() && !roomService.isCreator(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "선결제 방의 초대 링크는 방 만든 사람만 새로 만들 수 있어요.");
        }
        return replaceLink(roomId);
    }

    /** The caller holds the room lock. */
    private InviteResponse replaceLink(UUID roomId) {
        Instant now = Db.now();
        RoomPlans.Terms terms = plans.terms(roomId);
        Instant expiresAt = terms.prepaid() ? terms.keepUntil() : now.plus(config.expiry());
        if (!expiresAt.isAfter(now)) {
            throw new ApiException(ErrorCode.INVITE_INVALID, "보관 기간이 끝난 방은 초대 링크를 만들 수 없어요.");
        }
        jdbc.sql("UPDATE invites SET revoked_at = :now WHERE room_id = :roomId AND revoked_at IS NULL")
                .param("now", Db.ts(now))
                .param("roomId", roomId)
                .update();

        String code = newCode();
        jdbc.sql("""
                        INSERT INTO invites (id, room_id, code, expires_at, created_at)
                        VALUES (:id, :roomId, :code, :expiresAt, :now)
                        """)
                .param("id", UuidV7.generate())
                .param("roomId", roomId)
                .param("code", code)
                .param("expiresAt", Db.ts(expiresAt))
                .param("now", Db.ts(now))
                .update();
        return new InviteResponse(code, inviteUrl(code), expiresAt);
    }

    /** Public (no login): what the join screen shows before joining. */
    @Transactional(readOnly = true)
    public InvitePreviewResponse preview(String code) {
        InviteRow invite = findInvite(code);
        RoomResponse room;
        try {
            room = roomService.getRoom(invite.roomId());
        } catch (ApiException e) {
            throw inviteNotFound();
        }
        return invite.usableAt(Db.now())
                ? new InvitePreviewResponse(room.name(), room.memberCount(), true)
                : new InvitePreviewResponse(null, null, false);
    }

    /**
     * CLAUDE.md "참여": creates the participant, joins the invite's room under the same rules as
     * {@link #accept} and starts a session, all or nothing.
     */
    public Joined join(String code, String nickname, String profileColor, Boolean ageConfirmed, String pin) {
        // An unknown code is answered before anything about the person is checked or stored.
        InviteRow invite = findInvite(code);
        String pinHash = null;
        if (pin != null) {
            PinService.requireAcceptable(pin);
            // Hashing is slow on purpose: only for a join that can succeed, and before the
            // transaction, so that no connection or lock is held meanwhile.
            requireSeat(invite);
            pinHash = pins.hash(pin);
        }
        String hash = pinHash;
        return tx.execute(status -> {
            UUID userId = userService.createGuest(nickname, profileColor, ageConfirmed);
            if (hash != null) {
                pins.setInitial(userId, hash);
            }
            RoomResponse room = accept(userId, code);
            return new Joined(sessions.issue(userId), userService.get(userId), room);
        });
    }

    /** An early answer for a join that would be refused; {@link #accept} decides. */
    private void requireSeat(InviteRow invite) {
        if (!invite.usableAt(Db.now())) {
            throw inviteInvalid();
        }
        RoomResponse room = roomService.getRoom(invite.roomId());
        if (room.memberCount() >= room.maxMembers()) {
            throw roomFull();
        }
    }

    /** Public (no login): the members of a usable invite's room who can be recovered. */
    public List<PinService.PinMember> membersWithPin(String code) {
        return pins.membersWithPin(usableRoom(code).id());
    }

    /** Public (no login): brings a member of the invite's room back with their password. */
    public Joined recover(String code, UUID memberId, String pin) {
        RoomResponse room = usableRoom(code);
        SessionService.Session session = pins.recover(room.id(), memberId, pin);
        return new Joined(session, userService.get(session.userId()), room);
    }

    /** Unknown code or deleted room: NOT_FOUND. Expired or replaced: INVITE_INVALID. */
    private RoomResponse usableRoom(String code) {
        InviteRow invite = findInvite(code);
        RoomResponse room;
        try {
            room = roomService.getRoom(invite.roomId());
        } catch (ApiException e) {
            throw inviteNotFound();
        }
        if (!invite.usableAt(Db.now())) {
            throw inviteInvalid();
        }
        return room;
    }

    /**
     * Joins the invite's room. Already a member: returns the room unchanged.
     * Left before: clears left_at. Kicked by the creator: refused. Enforces the member cap of the room's plan and that no
     * current member has the same nickname: every way into a room goes through here (a Kakao
     * merge, which may bring in a duplicate, aside).
     */
    @Transactional
    public RoomResponse accept(UUID userId, String code) {
        InviteRow invite = findInvite(code);
        UUID roomId = invite.roomId();
        // User before room, as everywhere (a merge takes them in this order too).
        userService.lockActive(userId);

        // Row lock so two people cannot take the last seat at the same time.
        if (!roomService.lockRoom(roomId)) {
            throw inviteInvalid();
        }

        record Membership(boolean active, boolean kicked) {}
        Optional<Membership> membership = jdbc.sql("""
                        SELECT left_at IS NULL AS active, kicked_at IS NOT NULL AS kicked FROM room_members
                         WHERE room_id = :roomId AND user_id = :userId
                        """)
                .param("roomId", roomId)
                .param("userId", userId)
                .query((rs, n) -> new Membership(rs.getBoolean("active"), rs.getBoolean("kicked")))
                .optional();
        if (membership.isPresent() && membership.get().active()) {
            return roomService.getRoom(roomId);
        }
        if (membership.isPresent() && membership.get().kicked()) {
            throw new ApiException(ErrorCode.KICKED_FROM_ROOM, "방 만든 사람이 내보낸 방에는 다시 들어올 수 없어요.");
        }

        Instant now = Db.now();
        if (!invite.usableAt(now)) {
            throw inviteInvalid();
        }
        userService.requireAgeConfirmed(userId);
        RoomResponse room = roomService.getRoom(roomId);
        if (room.memberCount() >= room.maxMembers()) {
            throw roomFull();
        }
        // After the cap, and only on the way in: whoever is a member already is not asked.
        userService.requireNicknameFree(userId, roomId);

        if (membership.isPresent()) {
            jdbc.sql("""
                            UPDATE room_members SET left_at = NULL, rejoined_at = :now
                             WHERE room_id = :roomId AND user_id = :userId
                            """)
                    .param("roomId", roomId)
                    .param("userId", userId)
                    .param("now", Db.ts(now))
                    .update();
        } else {
            jdbc.sql("INSERT INTO room_members (room_id, user_id, joined_at) VALUES (:roomId, :userId, :now)")
                    .param("roomId", roomId)
                    .param("userId", userId)
                    .param("now", Db.ts(now))
                    .update();
        }
        return roomService.getRoom(roomId);
    }

    private InviteRow findInvite(String code) {
        return jdbc.sql("SELECT room_id, expires_at, revoked_at IS NOT NULL AS revoked FROM invites WHERE code = :code")
                .param("code", code)
                .query((rs, n) -> new InviteRow(
                        Db.uuid(rs, "room_id"), Db.instant(rs, "expires_at"), rs.getBoolean("revoked")))
                .optional()
                .orElseThrow(InviteService::inviteNotFound);
    }

    private String inviteUrl(String code) {
        String base = config.baseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/i/" + code;
    }

    private static String newCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    private static ApiException roomFull() {
        return new ApiException(ErrorCode.ROOM_FULL, "방 인원이 가득 찼어요.");
    }

    private static ApiException inviteNotFound() {
        return new ApiException(ErrorCode.NOT_FOUND, "초대 링크를 찾을 수 없어요.");
    }

    private static ApiException inviteInvalid() {
        return new ApiException(ErrorCode.INVITE_INVALID, "초대 링크가 만료됐어요. 새 링크를 받아 주세요.");
    }
}
