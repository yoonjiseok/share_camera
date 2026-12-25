package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.push.PushNotifier;
import com.sharecamera.push.QuietHours;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The pushes about gatherings: started, the summary after one ended, and the nudge when a
 * room has not met for a while. The last two are sent once each; the marker is in the
 * database (gatherings.summary_sent_at, rooms.reminder_sent_at), so a restart neither
 * repeats nor loses them. Neither is sent during the quiet hours.
 */
@Component
public class GatheringNotifier {

    private static final Logger log = LoggerFactory.getLogger(GatheringNotifier.class);

    private final JdbcClient jdbc;
    private final PushNotifier pushNotifier;
    private final QuietHours quietHours;
    private final Clock clock;
    private final Duration summaryMaxDelay;
    private final Duration reminderAfter;

    public GatheringNotifier(
            JdbcClient jdbc, PushNotifier pushNotifier, QuietHours quietHours, Clock clock, AppProperties properties) {
        this.jdbc = jdbc;
        this.pushNotifier = pushNotifier;
        this.quietHours = quietHours;
        this.clock = clock;
        this.summaryMaxDelay = properties.push().summaryMaxDelay();
        this.reminderAfter = properties.push().reminderAfter();
    }

    public void gatheringStarted(GatheringResponse gathering, UUID startedBy) {
        pushNotifier.gatheringStarted(gathering.roomId(), gathering.id(), startedBy);
    }

    /**
     * Called right after a gathering ended and every few minutes: sends the summaries that
     * are due. A failure is only logged, so it never fails the request that ended a gathering.
     */
    public void sendDueSummaries() {
        try {
            sendDueSummaries(now());
        } catch (RuntimeException e) {
            log.warn("Gathering summaries failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Sends the summary of every ended gathering that has not had one. During the quiet hours
     * nothing is sent and the gatherings stay due, so they are picked up by the first run
     * after the window. Each gathering is claimed in the same statement that finds it.
     *
     * @return number of gatherings whose summary was handed to the push sender
     */
    public int sendDueSummaries(Instant now) {
        if (quietHours.contains(now)) {
            return 0;
        }
        // Ended too long ago (the server was down): handled without sending.
        jdbc.sql("""
                        UPDATE gatherings SET summary_sent_at = :now
                         WHERE status = 'closed' AND summary_sent_at IS NULL AND ended_at < :oldest
                        """)
                .param("now", Db.ts(now))
                .param("oldest", Db.ts(now.minus(summaryMaxDelay)))
                .update();
        List<UUID> gatherings = jdbc.sql("""
                        UPDATE gatherings SET summary_sent_at = :now
                         WHERE status = 'closed' AND summary_sent_at IS NULL
                        RETURNING id
                        """)
                .param("now", Db.ts(now))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        // A gathering without photos gets no message; PushNotifier decides that.
        gatherings.forEach(pushNotifier::gatheringSummary);
        return gatherings.size();
    }

    public void sendDueReminders() {
        int rooms = sendDueReminders(now());
        if (rooms > 0) {
            log.info("Nudged {} room(s) to meet again", rooms);
        }
    }

    /**
     * Nudges the rooms whose latest gathering ended at least the configured time ago: not
     * deleted, two or more current members, nothing open, and that gathering had a photo. A
     * room is nudged once per gap: again only after a later gathering has ended. Never during
     * the quiet hours.
     *
     * @return number of rooms nudged
     */
    public int sendDueReminders(Instant now) {
        if (quietHours.contains(now)) {
            return 0;
        }
        List<UUID> rooms = jdbc.sql("""
                        UPDATE rooms r
                           SET reminder_sent_at = :now
                          FROM (SELECT DISTINCT ON (room_id) room_id, id, status, ended_at
                                  FROM gatherings
                                 ORDER BY room_id, started_at DESC, id DESC) latest
                         WHERE latest.room_id = r.id
                           AND r.deleted_at IS NULL
                           AND latest.status = 'closed' AND latest.ended_at <= :endedUntil
                           AND (r.reminder_sent_at IS NULL OR r.reminder_sent_at < latest.ended_at)
                           AND NOT EXISTS (SELECT 1 FROM gatherings o
                                            WHERE o.room_id = r.id AND o.status = 'open')
                           AND EXISTS (SELECT 1 FROM photos p
                                        WHERE p.gathering_id = latest.id AND p.status <> 'pending')
                           AND (SELECT count(*) FROM room_members m
                                 WHERE m.room_id = r.id AND m.left_at IS NULL) >= 2
                        RETURNING r.id
                        """)
                .param("now", Db.ts(now))
                .param("endedUntil", Db.ts(now.minus(reminderAfter)))
                .query((rs, n) -> Db.uuid(rs, "id"))
                .list();
        rooms.forEach(pushNotifier::gatheringReminder);
        return rooms.size();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
