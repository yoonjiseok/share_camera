package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The operator API switched on with a dummy token. */
abstract class AdminSupport extends IntegrationTest {

    static final String TOKEN = "test-only-dummy-admin-token-0123456789";

    @DynamicPropertySource
    static void adminProperties(DynamicPropertyRegistry registry) {
        registry.add("app.admin.token", () -> TOKEN);
        // Several application contexts share one PostgreSQL: keep this one's pool small.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 4);
    }

    Response adminGet(String path) throws Exception {
        return callWithAuthorization(HttpMethod.GET, path, "Bearer " + TOKEN, null);
    }

    Response adminPost(String path, Object body) throws Exception {
        return callWithAuthorization(HttpMethod.POST, path, "Bearer " + TOKEN, body);
    }

    static Map<String, Object> reason() {
        return Map.of("reason", "test reason");
    }

    static UUID uuid(String id) {
        return UUID.fromString(id);
    }

    String upload(Session who, String gatheringId) throws Exception {
        return uploadPhoto(who, gatheringId).get("id").asText();
    }

    /** The audit rows written about one target. */
    List<Map<String, Object>> audit(String targetId) {
        return jdbc.sql("""
                        SELECT action, target_type, detail::text AS detail FROM operator_actions
                         WHERE target_id = :id ORDER BY created_at, id
                        """)
                .param("id", uuid(targetId))
                .query()
                .listOfRows();
    }

    JsonNode auditDetail(String targetId, String action) throws Exception {
        List<Map<String, Object>> rows = audit(targetId).stream()
                .filter(row -> row.get("action").equals(action))
                .toList();
        assertThat(rows).hasSize(1);
        return objectMapper.readTree((String) rows.get(0).get("detail"));
    }

    /** The reasons the three files of a photo are queued under. */
    List<String> queuedReasons(String photoId) {
        return jdbc.sql("""
                        SELECT d.reason FROM storage_deletions d
                          JOIN photos p ON d.object_key IN (p.original_key, p.thumb_key, p.preview_key)
                         WHERE p.id = :id AND d.reason <> 'upload_staging' AND d.reason <> 'unfinished_copy'
                        """)
                .param("id", uuid(photoId))
                .query(String.class)
                .list();
    }

    void assertTakenOut(String photoId, String reason) {
        assertThat(photoStatus(photoId)).isEqualTo("removed");
        assertThat(queuedReasons(photoId)).containsExactly(reason, reason, reason);
    }

    void assertUntouched(String photoId) {
        assertThat(photoStatus(photoId)).isEqualTo("ready");
        assertThat(queuedReasons(photoId)).isEmpty();
    }
}
