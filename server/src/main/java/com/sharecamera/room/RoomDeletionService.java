package com.sharecamera.room;

import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.config.AppProperties;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.user.UserService;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deleting a room, by its creator. Irreversible: the files of every photo go.
 *
 * <p>First the room is marked deleted and its links are revoked, in one transaction under the
 * room lock; from its commit on nobody gets at anything in the room. Then the photos are taken
 * out a batch per transaction and the gatherings closed. What a crash leaves of that second step
 * is finished by calling again or by {@link RoomDeletionJob}. Memberships, hearts, reports and
 * payments stay, and no money is returned.
 */
@Service
public class RoomDeletionService {

    private static final Logger log = LoggerFactory.getLogger(RoomDeletionService.class);

    private record Room(UUID createdBy, boolean deleted) {}

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final RoomService roomService;
    private final UserService userService;
    private final PhotoRemover remover;
    private final int batchSize;

    public RoomDeletionService(
            JdbcClient jdbc,
            TransactionTemplate tx,
            RoomService roomService,
            UserService userService,
            PhotoRemover remover,
            AppProperties properties) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.roomService = roomService;
        this.userService = userService;
        this.remover = remover;
        this.batchSize = properties.moderation().removalBatchSize();
    }

    /** Only the room's creator, while a member. Deleting a deleted room again is a success. */
    public void delete(UUID userId, UUID roomId) {
        // Asked without a lock first, so that nobody else can make the room's work wait.
        require(userId, roomId, find(roomId, ""));
        tx.executeWithoutResult(status -> mark(userId, roomId));
        removeContents(roomId);
    }

    /**
     * The same deletion on the operator's behalf, whoever the creator is now (also one who
     * withdrew). Refused while subscribed, like the creator's.
     *
     * @param record run in the transaction that marks the room deleted
     */
    public void deleteByOperator(UUID roomId, Runnable record) {
        UUID creatorId = find(roomId, "").createdBy();
        tx.executeWithoutResult(status -> {
            // Same order as the creator's deletion: user row, room row.
            jdbc.sql("SELECT id FROM users WHERE id = :id FOR SHARE")
                    .param("id", creatorId)
                    .query()
                    .listOfRows();
            if (!find(roomId, " FOR UPDATE").deleted()) {
                markDeleted(
                        roomId,
                        "구독 중인 방은 지울 수 없어요. 구독이 끝나거나 마지막 결제를 환불한 뒤 다시 지워 주세요.");
            }
            record.run();
        });
        removeContents(roomId);
    }

    /** Finishes what a cut-off deletion left, room by room. */
    public int finishUnfinished() {
        List<UUID> roomIds = jdbc.sql("""
                        SELECT r.id FROM rooms r
                         WHERE r.deleted_at IS NOT NULL
                           AND (EXISTS (SELECT 1 FROM photos p WHERE p.room_id = r.id AND p.status <> 'removed')
                                OR EXISTS (SELECT 1 FROM gatherings g WHERE g.room_id = r.id AND g.status = 'open'))
                         ORDER BY r.deleted_at, r.id
                        """)
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        int failed = 0;
        for (UUID roomId : roomIds) {
            try {
                removeContents(roomId);
            } catch (RuntimeException e) {
                failed++;
                log.error("Finishing the deletion of room {} failed", roomId, e);
            }
        }
        return failed;
    }

    /**
     * FOR UPDATE, unlike elsewhere: it also waits for uploads being started (see
     * {@link RoomService#holdRoom}), so none can slip in behind the removal. No gathering is
     * locked in this transaction, so it cannot deadlock with their foreign key checks.
     */
    private void mark(UUID userId, UUID roomId) {
        userService.lockActive(userId);
        Room room = find(roomId, " FOR UPDATE");
        require(userId, roomId, room);
        if (room.deleted()) {
            return;
        }
        markDeleted(roomId, "구독 중인 방은 지울 수 없어요. 구독을 먼저 해지해 주세요.");
    }

    /** The caller holds the room FOR UPDATE and has checked that it is not deleted yet. */
    private void markDeleted(UUID roomId, String subscribedMessage) {
        // In force until its period is over, also when cancellation was asked for.
        boolean subscribed = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM subscriptions WHERE room_id = :roomId AND status = 'active')
                        """)
                .param("roomId", roomId)
                .query(Boolean.class)
                .single();
        if (subscribed) {
            throw new ApiException(ErrorCode.SUBSCRIPTION_ACTIVE, subscribedMessage);
        }
        jdbc.sql("UPDATE rooms SET deleted_at = :now WHERE id = :id")
                .param("now", Db.ts(Db.now()))
                .param("id", roomId)
                .update();
        jdbc.sql("UPDATE invites SET revoked_at = :now WHERE room_id = :roomId AND revoked_at IS NULL")
                .param("now", Db.ts(Db.now()))
                .param("roomId", roomId)
                .update();
    }

    private Room find(UUID roomId, String lock) {
        return jdbc.sql("SELECT created_by, deleted_at IS NOT NULL AS deleted FROM rooms WHERE id = :id" + lock)
                .param("id", roomId)
                .query((rs, n) -> new Room(Db.uuid(rs, "created_by"), rs.getBoolean("deleted")))
                .optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "방을 찾을 수 없어요."));
    }

    private void require(UUID userId, UUID roomId, Room room) {
        if (!roomService.isMember(roomId, userId)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "이 방의 멤버만 볼 수 있어요.");
        }
        if (!room.createdBy().equals(userId)) {
            if (room.deleted()) {
                throw RoomService.roomDeleted();
            }
            throw new ApiException(ErrorCode.FORBIDDEN, "방을 만든 사람만 할 수 있어요.");
        }
    }

    /** Only for a room that is marked deleted; the remover checks that again. */
    private void removeContents(UUID roomId) {
        int removed;
        do {
            removed = tx.execute(status -> {
                lockContents(roomId);
                return remover.removeOfDeletedRoom(roomId, batchSize, Db.now());
            });
        } while (removed > 0);
        tx.executeWithoutResult(status -> {
            lockContents(roomId);
            jdbc.sql("""
                            UPDATE gatherings g
                               SET status = 'closed', photo_count = 0,
                                   ended_at = CASE WHEN g.status = 'open' THEN :now ELSE g.ended_at END
                              FROM rooms r
                             WHERE r.id = g.room_id AND r.id = :roomId AND r.deleted_at IS NOT NULL
                            """)
                    .param("now", Db.ts(Db.now()))
                    .param("roomId", roomId)
                    .update();
        });
    }

    /** The usual order: the creator's row (removed_by refers to it), the room, its gatherings. */
    private void lockContents(UUID roomId) {
        jdbc.sql("""
                        SELECT id FROM users WHERE id = (SELECT created_by FROM rooms WHERE id = :roomId)
                           FOR KEY SHARE
                        """)
                .param("roomId", roomId)
                .query()
                .listOfRows();
        jdbc.sql("SELECT id FROM rooms WHERE id = :id FOR NO KEY UPDATE")
                .param("id", roomId)
                .query()
                .listOfRows();
        jdbc.sql("SELECT id FROM gatherings WHERE room_id = :roomId ORDER BY id FOR UPDATE")
                .param("roomId", roomId)
                .query()
                .listOfRows();
    }
}
