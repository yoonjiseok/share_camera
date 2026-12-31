package com.sharecamera.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The trail of what the operator changed. Written in the transaction of the change. */
@Component
class OperatorAudit {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    OperatorAudit(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    /** @param detail ids, counts, flags and the operator's reason; no personal data */
    UUID record(String action, String targetType, UUID targetId, Map<String, ?> detail) {
        UUID id = UuidV7.generate();
        String json;
        try {
            json = objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        jdbc.sql("""
                        INSERT INTO operator_actions (id, action, target_type, target_id, detail, created_at)
                        VALUES (:id, :action, :targetType, :targetId, CAST(:detail AS jsonb), :now)
                        """)
                .param("id", id)
                .param("action", action)
                .param("targetType", targetType)
                .param("targetId", targetId)
                .param("detail", json)
                .param("now", Db.ts(Db.now()))
                .update();
        return id;
    }

    /** Adds to the "removed" count of a row of a removal that goes in several transactions. */
    void addRemoved(UUID id, int count) {
        jdbc.sql("""
                        UPDATE operator_actions
                           SET detail = jsonb_set(detail, '{removed}',
                                                  to_jsonb((detail->>'removed')::int + CAST(:count AS int)))
                         WHERE id = :id
                        """)
                .param("count", count)
                .param("id", id)
                .update();
    }
}
