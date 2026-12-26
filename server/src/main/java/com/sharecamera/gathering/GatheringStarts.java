package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import com.sharecamera.plan.RoomPlans;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * How often a free room may start a gathering (CLAUDE.md "모임 시작"): a number of times per
 * Korean calendar day, every gathering started that day counting, open or closed. Starting asks
 * under the room lock; the room page asks to explain the button.
 */
@Component
public class GatheringStarts {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final int perDay;

    public GatheringStarts(JdbcClient jdbc, Clock clock, AppProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.perDay = properties.limit().freeGatheringStartsPerDay();
    }

    public int perDay() {
        return perDay;
    }

    /**
     * For a free room only.
     *
     * @return when the next gathering can be started, if today's are used up; otherwise null
     */
    public Instant blockedUntil(UUID roomId) {
        LocalDate today = RoomPlans.today(clock.instant());
        int started = jdbc.sql("""
                        SELECT count(*) FROM gatherings
                         WHERE room_id = :roomId AND started_at >= :from AND started_at < :until
                        """)
                .param("roomId", roomId)
                .param("from", Db.ts(startOf(today)))
                .param("until", Db.ts(startOf(today.plusDays(1))))
                .query(Integer.class)
                .single();
        return started < perDay ? null : startOf(today.plusDays(1));
    }

    private static Instant startOf(LocalDate day) {
        return day.atStartOfDay(RoomPlans.ZONE).toInstant();
    }
}
