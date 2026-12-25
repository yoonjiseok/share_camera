package com.sharecamera.push;

import com.sharecamera.common.Db;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The notification kinds of CLAUDE.md "알림". Decides who gets what and hands the messages
 * to the PushSender.
 *
 * Every kind respects the member's per-room switch: notify_gathering, notify_new_photo,
 * notify_limit, notify_locked_expiring, notify_summary and notify_reminder.
 * notify_locked_expiring is the "삭제 예정" switch and covers both deletion notices (locked
 * photos expiring, grace period ending).
 *
 * When a push goes out (quiet hours, once only) is decided by the callers.
 *
 * Sending happens on a background thread so a slow push provider never delays an API
 * response. A failed push is only logged: notifications are best effort.
 */
@Component
public class PushNotifier {

    public static final String KIND_GATHERING_STARTED = "gathering_started";
    public static final String KIND_NEW_PHOTOS = "new_photos";
    public static final String KIND_LIMIT_APPROACHING = "limit_approaching";
    public static final String KIND_LOCKED_EXPIRING = "locked_expiring";
    public static final String KIND_GRACE_EXPIRING = "grace_expiring";
    public static final String KIND_GATHERING_SUMMARY = "gathering_summary";
    public static final String KIND_GATHERING_REMINDER = "gathering_reminder";

    private static final Logger log = LoggerFactory.getLogger(PushNotifier.class);

    private record Recipient(UUID userId, String pushToken) {}

    private record GatheringInfo(UUID roomId, String roomName) {}

    private record UploaderPhotos(UUID uploaderId, int count, boolean hearted) {}

    private record Summary(int count, boolean hearted) {}

    private record EndedGathering(UUID roomId, String name) {}

    private final JdbcClient jdbc;
    private final PushSender sender;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "push-notifier");
        thread.setDaemon(true);
        return thread;
    });

    public PushNotifier(JdbcClient jdbc, PushSender sender) {
        this.jdbc = jdbc;
        this.sender = sender;
    }

    /** To members with the gathering switch on, except the one who started it. */
    public void gatheringStarted(UUID roomId, UUID gatheringId, UUID startedBy) {
        inBackground(() -> {
            String roomName = roomName(roomId);
            String nickname = jdbc.sql("SELECT nickname FROM users WHERE id = :id")
                    .param("id", startedBy)
                    .query((rs, n) -> rs.getString("nickname"))
                    .optional()
                    .orElse(null);
            String body = (nickname == null ? "친구" : nickname) + "님이 모임을 시작했어요. 사진을 찍어 보세요!";
            List<String> tokens = recipients(roomId, "AND m.notify_gathering").stream()
                    .filter(r -> !r.userId().equals(startedBy))
                    .map(Recipient::pushToken)
                    .toList();
            send(tokens, new PushMessage(roomName, body, data(KIND_GATHERING_STARTED, roomId, gatheringId)));
        });
    }

    /**
     * One batched notification per gathering. Each member is told how many photos other
     * people uploaded; photos of people they blocked are not counted.
     *
     * @param countByUploader visible (not locked) photos uploaded since the last notification
     */
    public void newPhotos(UUID gatheringId, Map<UUID, Integer> countByUploader) {
        inBackground(() -> {
            Optional<GatheringInfo> gathering = gathering(gatheringId);
            if (gathering.isEmpty()) {
                return;
            }
            UUID roomId = gathering.get().roomId();
            // Recipients that get the same count share one message.
            Map<Integer, List<String>> tokensByCount = new LinkedHashMap<>();
            Map<UUID, Integer> countByRecipient = new LinkedHashMap<>();
            for (Recipient recipient : recipients(roomId, "AND m.notify_new_photo")) {
                int count = countByRecipient.computeIfAbsent(
                        recipient.userId(), userId -> countFor(userId, countByUploader));
                if (count > 0) {
                    tokensByCount.computeIfAbsent(count, c -> new ArrayList<>()).add(recipient.pushToken());
                }
            }
            tokensByCount.forEach((count, tokens) -> send(
                    tokens,
                    new PushMessage(
                            gathering.get().roomName(),
                            "새 사진 " + count + "장이 올라왔어요.",
                            data(KIND_NEW_PHOTOS, roomId, gatheringId))));
        });
    }

    /** To members with the limit switch on: the gathering is close to the free limit. */
    public void limitApproaching(UUID gatheringId, int photoCount, int limit) {
        inBackground(() -> {
            Optional<GatheringInfo> gathering = gathering(gatheringId);
            if (gathering.isEmpty()) {
                return;
            }
            UUID roomId = gathering.get().roomId();
            String body = "이번 모임 사진이 " + photoCount + "장이에요. 무료는 " + limit + "장까지 볼 수 있고, 넘는 사진은 잠겨요.";
            send(
                    tokens(recipients(roomId, "AND m.notify_limit")),
                    new PushMessage(
                            gathering.get().roomName(), body, data(KIND_LIMIT_APPROACHING, roomId, gatheringId)));
        });
    }

    /** To members with the deletion-notice switch on: locked photos of the room are about to be deleted. */
    public void lockedPhotosExpiring(UUID roomId, int photoCount, Duration timeLeft) {
        inBackground(() -> {
            String body = "잠긴 사진 " + photoCount + "장이 " + timeLeft.toDays() + "일 뒤 삭제돼요. 구독하면 모두 볼 수 있어요.";
            send(
                    tokens(recipients(roomId, "AND m.notify_locked_expiring")),
                    new PushMessage(roomName(roomId), body, data(KIND_LOCKED_EXPIRING, roomId, null)));
        });
    }

    /**
     * To members with the deletion-notice switch on: the room is no longer a subscribed room
     * and its grace period is about to end, after which the free retention applies to old gatherings.
     */
    public void graceExpiring(UUID roomId, Duration timeLeft) {
        inBackground(() -> {
            String body = "구독 중인 멤버가 없어서 " + timeLeft.toDays() + "일 뒤부터 오래된 모임 사진이 삭제돼요. 구독하면 계속 보관돼요.";
            send(
                    tokens(recipients(roomId, "AND m.notify_locked_expiring")),
                    new PushMessage(roomName(roomId), body, data(KIND_GRACE_EXPIRING, roomId, null)));
        });
    }

    /**
     * To members with the summary switch on, after a gathering ended: how many photos it
     * collected. Removed photos are not counted, nor are photos of people the member blocked
     * (as in the album). Nothing is sent for a gathering without photos.
     */
    public void gatheringSummary(UUID gatheringId) {
        inBackground(() -> {
            Optional<EndedGathering> gathering = jdbc.sql("""
                            SELECT g.room_id, r.name || ' · ' || g.name AS name FROM gatherings g JOIN rooms r ON r.id = g.room_id
                             WHERE g.id = :id AND r.deleted_at IS NULL
                            """)
                    .param("id", gatheringId)
                    .query((rs, n) -> new EndedGathering(Db.uuid(rs, "room_id"), rs.getString("name")))
                    .optional();
            List<UploaderPhotos> photos = jdbc.sql("""
                            SELECT uploader_id, count(*) AS photo_count, bool_or(heart_count > 0) AS hearted
                              FROM photos
                             WHERE gathering_id = :id AND status = 'ready'
                             GROUP BY uploader_id
                            """)
                    .param("id", gatheringId)
                    .query((rs, n) -> new UploaderPhotos(
                            Db.uuid(rs, "uploader_id"), rs.getInt("photo_count"), rs.getBoolean("hearted")))
                    .list();
            if (gathering.isEmpty() || photos.isEmpty()) {
                return;
            }
            UUID roomId = gathering.get().roomId();
            // Recipients that see the same album share one message.
            Map<Summary, List<String>> tokensBySummary = new LinkedHashMap<>();
            Map<UUID, Summary> summaryByRecipient = new LinkedHashMap<>();
            for (Recipient recipient : recipients(roomId, "AND m.notify_summary")) {
                Summary summary = summaryByRecipient.computeIfAbsent(recipient.userId(), userId -> {
                    List<UUID> blocked = blockedBy(userId);
                    List<UploaderPhotos> visible = photos.stream()
                            .filter(p -> !blocked.contains(p.uploaderId()))
                            .toList();
                    return new Summary(
                            visible.stream().mapToInt(UploaderPhotos::count).sum(),
                            visible.stream().anyMatch(UploaderPhotos::hearted));
                });
                if (summary.count() > 0) {
                    tokensBySummary.computeIfAbsent(summary, s -> new ArrayList<>()).add(recipient.pushToken());
                }
            }
            tokensBySummary.forEach((summary, tokens) -> send(
                    tokens,
                    new PushMessage(
                            gathering.get().name(),
                            "사진 " + summary.count() + "장이 모였어요. "
                                    + (summary.hearted() ? "하트 많이 받은 사진을 확인해 보세요." : "앨범에서 확인해 보세요."),
                            data(KIND_GATHERING_SUMMARY, roomId, gatheringId))));
        });
    }

    /** To members with the reminder switch on: the room has not met for a while. */
    public void gatheringReminder(UUID roomId) {
        inBackground(() -> {
            String roomName = roomName(roomId);
            send(
                    tokens(recipients(roomId, "AND m.notify_reminder")),
                    new PushMessage(
                            roomName,
                            "이번 달은 언제 모여요?",
                            data(KIND_GATHERING_REMINDER, roomId, null)));
        });
    }

    private int countFor(UUID recipientId, Map<UUID, Integer> countByUploader) {
        List<UUID> blocked = blockedBy(recipientId);
        return countByUploader.entrySet().stream()
                .filter(e -> !e.getKey().equals(recipientId) && !blocked.contains(e.getKey()))
                .mapToInt(Map.Entry::getValue)
                .sum();
    }

    private List<UUID> blockedBy(UUID userId) {
        return jdbc.sql("SELECT blocked_id FROM blocks WHERE blocker_id = :userId")
                .param("userId", userId)
                .query((rs, n) -> Db.uuid(rs, "blocked_id"))
                .list();
    }

    private List<Recipient> recipients(UUID roomId, String memberCondition) {
        return jdbc.sql("""
                        SELECT m.user_id, d.push_token
                          FROM room_members m
                          JOIN devices d ON d.user_id = m.user_id
                         WHERE m.room_id = :roomId AND m.left_at IS NULL
                        """ + memberCondition)
                .param("roomId", roomId)
                .query((rs, n) -> new Recipient(Db.uuid(rs, "user_id"), rs.getString("push_token")))
                .list();
    }

    private static List<String> tokens(List<Recipient> recipients) {
        return recipients.stream().map(Recipient::pushToken).toList();
    }

    private Optional<GatheringInfo> gathering(UUID gatheringId) {
        return jdbc.sql("""
                        SELECT g.room_id, r.name FROM gatherings g JOIN rooms r ON r.id = g.room_id
                         WHERE g.id = :id
                        """)
                .param("id", gatheringId)
                .query((rs, n) -> new GatheringInfo(Db.uuid(rs, "room_id"), rs.getString("name")))
                .optional();
    }

    private String roomName(UUID roomId) {
        return jdbc.sql("SELECT name FROM rooms WHERE id = :id")
                .param("id", roomId)
                .query(String.class)
                .optional()
                .orElse("");
    }

    private static Map<String, String> data(String kind, UUID roomId, UUID gatheringId) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("kind", kind);
        data.put("roomId", roomId.toString());
        if (gatheringId != null) {
            data.put("gatheringId", gatheringId.toString());
        }
        return data;
    }

    private void send(List<String> pushTokens, PushMessage message) {
        if (pushTokens.isEmpty()) {
            return;
        }
        List<String> unregistered = sender.send(pushTokens, message);
        if (!unregistered.isEmpty()) {
            // The app was uninstalled or its token was replaced: forget these devices.
            jdbc.sql("DELETE FROM devices WHERE push_token IN (:tokens)")
                    .param("tokens", unregistered)
                    .update();
        }
    }

    private void inBackground(Runnable task) {
        executor.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                // Type only: the message could contain a push token.
                log.warn("Push notification failed: {}", e.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }
}
