package com.sharecamera.moderation;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.room.RoomService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The room creator's tools (CLAUDE.md "방 관리"): taking out other people's photos, and kicking
 * participants. They work in every plan, only for the creator and only while a member.
 *
 * <p>Every transaction here locks in the usual order: the user rows involved, the room row, then
 * (in {@link PhotoRemover}) the gathering rows. The room row is taken FOR NO KEY UPDATE, which
 * upload completion, joining and link creation all wait for.
 */
@Service
public class ModerationService {

    /** @param inviteLinkPredatesKick the usable invite link is older than a kick */
    public record KickResult(int removedPhotoCount, boolean inviteLinkPredatesKick) {}

    public record KickedParticipant(
            UUID userId, String nickname, String profileColor, Instant kickedAt, int photoCount) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final RoomService roomService;
    private final PhotoRemover remover;
    private final AppProperties.Moderation config;

    public ModerationService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            RoomService roomService,
            PhotoRemover remover,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.roomService = roomService;
        this.remover = remover;
        this.config = properties.moderation();
    }

    /**
     * Takes the named photos out, all or none of the request: one id that is not a photo of this
     * room refuses it. Photos already gone are passed over.
     *
     * @return number of photos removed by this call
     */
    public int removePhotos(UUID creatorId, UUID roomId, List<UUID> photoIds) {
        roomService.requireModerator(roomId, creatorId);
        if (photoIds == null
                || photoIds.isEmpty()
                || photoIds.size() > config.maxPhotosPerRequest()
                || photoIds.stream().anyMatch(id -> id == null)) {
            throw new ApiException(
                    ErrorCode.VALIDATION, "사진은 한 번에 1~" + config.maxPhotosPerRequest() + "장까지 뺄 수 있어요.");
        }
        Set<UUID> ids = new LinkedHashSet<>(photoIds);
        return tx.execute(status -> {
            List<UUID> uploaders = jdbc.sql("SELECT DISTINCT uploader_id FROM photos WHERE id IN (:ids)")
                    .param("ids", ids)
                    .query((rs, n) -> Db.uuid(rs, "uploader_id"))
                    .list();
            lockAsModerator(creatorId, roomId, uploaders);
            int inRoom = jdbc.sql("SELECT count(*) FROM photos WHERE id IN (:ids) AND room_id = :roomId")
                    .param("ids", ids)
                    .param("roomId", roomId)
                    .query(Integer.class)
                    .single();
            if (inRoom != ids.size()) {
                throw new ApiException(ErrorCode.NOT_FOUND, "이 방에 없는 사진이 있어요.");
            }
            return remover.removeByCreator(creatorId, roomId, ids, null, Db.now());
        });
    }

    /**
     * Takes out every photo one participant has in this room, unfinished uploads included, a
     * batch per transaction. A call that was cut off can simply be made again.
     *
     * @return number of photos removed by this call
     */
    public int removeAllOf(UUID creatorId, UUID roomId, UUID participantId) {
        roomService.requireModerator(roomId, creatorId);
        requireParticipant(roomId, participantId);
        return removeBatches(creatorId, roomId, participantId);
    }

    /**
     * Ends the participant's membership and keeps them out. Kicking someone who is kicked
     * already changes nothing, apart from removing their photos when asked to.
     */
    public KickResult kick(UUID creatorId, UUID roomId, UUID participantId, boolean removePhotos) {
        roomService.requireModerator(roomId, creatorId);
        int unfinished = tx.execute(status -> {
            lockAsModerator(creatorId, roomId, List.of(participantId));
            if (participantId.equals(creatorId)) {
                throw new ApiException(ErrorCode.VALIDATION, "나 자신은 내보낼 수 없어요.");
            }
            requireParticipant(roomId, participantId);
            requireNotPayer(roomId, participantId);
            Instant now = Db.now();
            jdbc.sql("""
                            UPDATE room_members
                               SET left_at = COALESCE(left_at, :now), kicked_at = COALESCE(kicked_at, :now)
                             WHERE room_id = :roomId AND user_id = :userId
                            """)
                    .param("now", Db.ts(now))
                    .param("roomId", roomId)
                    .param("userId", participantId)
                    .update();
            // Their uploads under way are refused from now on; what they sent so far goes.
            List<UUID> pending = jdbc.sql("""
                            SELECT id FROM photos
                             WHERE room_id = :roomId AND uploader_id = :userId AND status = 'pending'
                             ORDER BY gathering_id, id
                            """)
                    .param("roomId", roomId)
                    .param("userId", participantId)
                    .query((rs, n) -> Db.uuid(rs, "id"))
                    .list();
            return remover.removeByCreator(creatorId, roomId, pending, participantId, now);
        });
        int removed = removePhotos ? unfinished + removeBatches(creatorId, roomId, participantId) : 0;
        return new KickResult(removed, roomService.inviteLinkPredatesKick(roomId));
    }

    /** The participant may join again through an invite. Removed photos stay removed. */
    public void unkick(UUID creatorId, UUID roomId, UUID participantId) {
        roomService.requireModerator(roomId, creatorId);
        tx.executeWithoutResult(status -> {
            lockAsModerator(creatorId, roomId, List.of(participantId));
            requireParticipant(roomId, participantId);
            jdbc.sql("UPDATE room_members SET kicked_at = NULL WHERE room_id = :roomId AND user_id = :userId")
                    .param("roomId", roomId)
                    .param("userId", participantId)
                    .update();
        });
    }

    /** Who is kept out, latest first. */
    public List<KickedParticipant> kicked(UUID creatorId, UUID roomId) {
        roomService.requireModerator(roomId, creatorId);
        return jdbc.sql("""
                        SELECT u.id, u.nickname, u.profile_color, m.kicked_at,
                               (SELECT count(*) FROM photos p
                                 WHERE p.room_id = m.room_id AND p.uploader_id = u.id AND p.status = 'ready')
                                   AS photo_count
                          FROM room_members m
                          JOIN users u ON u.id = m.user_id
                         WHERE m.room_id = :roomId AND m.kicked_at IS NOT NULL
                         ORDER BY m.kicked_at DESC, u.id
                        """)
                .param("roomId", roomId)
                .query((rs, n) -> new KickedParticipant(
                        Db.uuid(rs, "id"),
                        rs.getString("nickname"),
                        rs.getString("profile_color"),
                        Db.instant(rs, "kicked_at"),
                        rs.getInt("photo_count")))
                .list();
    }

    private int removeBatches(UUID creatorId, UUID roomId, UUID participantId) {
        // Listed once, so that someone still uploading cannot keep this running.
        List<UUID> ids = jdbc.sql("""
                        SELECT id FROM photos
                         WHERE room_id = :roomId AND uploader_id = :userId AND status <> 'removed'
                         ORDER BY gathering_id, uploaded_at, id
                        """)
                .param("roomId", roomId)
                .param("userId", participantId)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        int removed = 0;
        for (int from = 0; from < ids.size(); from += config.removalBatchSize()) {
            List<UUID> batch = ids.subList(from, Math.min(ids.size(), from + config.removalBatchSize()));
            removed += tx.execute(status -> {
                lockAsModerator(creatorId, roomId, List.of(participantId));
                return remover.removeByCreator(creatorId, roomId, batch, participantId, Db.now());
            });
        }
        return removed;
    }

    /**
     * Locks the users (in id order) and then the room, and asks again whether the caller may
     * moderate: they may have left or withdrawn meanwhile.
     */
    private void lockAsModerator(UUID creatorId, UUID roomId, List<UUID> others) {
        List<UUID> userIds = new ArrayList<>(others);
        userIds.add(creatorId);
        jdbc.sql("SELECT id FROM users WHERE id IN (:ids) ORDER BY id FOR SHARE")
                .param("ids", userIds)
                .query()
                .listOfRows();
        // Not FOR UPDATE: an upload being started refers to the room and must not be in the way.
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", roomId)
                .query()
                .listOfRows();
        roomService.requireModerator(roomId, creatorId);
    }

    /** Someone who is or was a member of the room. */
    private void requireParticipant(UUID roomId, UUID participantId) {
        boolean known = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM room_members WHERE room_id = :roomId AND user_id = :userId)
                        """)
                .param("roomId", roomId)
                .param("userId", participantId)
                .query(Boolean.class)
                .single();
        if (!known) {
            throw new ApiException(ErrorCode.NOT_FOUND, "이 방의 참여자가 아니에요.");
        }
    }

    /** The creator pays and cannot be kicked, so this never holds; it must not silently. */
    private void requireNotPayer(UUID roomId, UUID participantId) {
        boolean payer = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM subscriptions
                                        WHERE room_id = :roomId AND payer_id = :userId AND status = 'active')
                        """)
                .param("roomId", roomId)
                .param("userId", participantId)
                .query(Boolean.class)
                .single();
        if (payer) {
            throw new IllegalStateException("the payer of a room's subscription is not its creator");
        }
    }
}
