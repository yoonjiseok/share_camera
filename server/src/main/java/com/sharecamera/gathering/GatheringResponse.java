package com.sharecamera.gathering;

import com.sharecamera.common.Db;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

public record GatheringResponse(
        UUID id, UUID roomId, String name, String status, Instant startedAt, Instant endedAt, int photoCount) {

    public static final String COLUMNS = "id, room_id, name, status, started_at, ended_at, photo_count";

    public static GatheringResponse fromRow(ResultSet rs, int rowNum) throws SQLException {
        return new GatheringResponse(
                Db.uuid(rs, "id"),
                Db.uuid(rs, "room_id"),
                rs.getString("name"),
                rs.getString("status"),
                Db.instant(rs, "started_at"),
                Db.instant(rs, "ended_at"),
                rs.getInt("photo_count"));
    }
}
