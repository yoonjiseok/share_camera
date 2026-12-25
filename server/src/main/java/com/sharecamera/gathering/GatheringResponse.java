package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * @param number 1-based position among the room's gatherings in start order. Counted when
 *     read, not stored.
 */
public record GatheringResponse(
        UUID id,
        UUID roomId,
        int number,
        String name,
        String status,
        Instant startedAt,
        Instant endedAt,
        int photoCount) {

    /** Complete up to the WHERE clause; the gatherings table is aliased {@code g}. */
    public static final String SELECT = """
            SELECT g.id, g.room_id, g.name, g.status, g.started_at, g.ended_at, g.photo_count,
                   (SELECT count(*) FROM gatherings o
                     WHERE o.room_id = g.room_id
                       AND (o.started_at, o.id) <= (g.started_at, g.id)) AS number
              FROM gatherings g
            """;

    public static GatheringResponse fromRow(ResultSet rs, int rowNum) throws SQLException {
        return new GatheringResponse(
                Db.uuid(rs, "id"),
                Db.uuid(rs, "room_id"),
                rs.getInt("number"),
                rs.getString("name"),
                rs.getString("status"),
                Db.instant(rs, "started_at"),
                Db.instant(rs, "ended_at"),
                rs.getInt("photo_count"));
    }
}
