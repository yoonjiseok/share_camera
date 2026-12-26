package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/** V6 to the latest on a database that already has rows in every table they change. */
class MigrationV6Test {

    @Test
    void v6ToV8MigrateADatabaseWithData() throws Exception {
        var postgres = IntegrationTest.POSTGRES;
        String name = "migration_v6_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = connect(postgres.getJdbcUrl());
                Statement statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        String url = postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/" + name);
        flyway(url, "5").migrate();

        try (Connection connection = connect(url);
                Statement db = connection.createStatement()) {
            db.execute("""
                    INSERT INTO users (id, status, created_at) VALUES
                        ('00000000-0000-0000-0000-000000000001', 'active', now()),
                        ('00000000-0000-0000-0000-000000000002', 'active', now());
                    INSERT INTO auth_identities (id, user_id, provider, provider_user_id, apple_refresh_token_enc, created_at)
                    VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 'kakao', 'k1', NULL, now()),
                           (gen_random_uuid(), '00000000-0000-0000-0000-000000000002', 'apple', 'a1', 'enc', now());
                    INSERT INTO provider_unlinks (id, user_id, provider, payload, next_attempt_at, created_at)
                    VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000002', 'apple', 'enc', now(), now()),
                           (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 'kakao', 'k0', now(), now());
                    INSERT INTO devices (id, user_id, platform, push_token, created_at, updated_at)
                    VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 'ios', 'dummy', now(), now());
                    INSERT INTO rooms (id, name, created_by, max_members, created_at, coverage_ended_at,
                                       coverage_notice_sent_at, reminder_sent_at)
                    VALUES ('00000000-0000-0000-0000-00000000000a', 'r', '00000000-0000-0000-0000-000000000001', 10,
                            now(), now(), now(), now());
                    INSERT INTO room_members (room_id, user_id, joined_at, notify_summary)
                    VALUES ('00000000-0000-0000-0000-00000000000a', '00000000-0000-0000-0000-000000000001', now(), false);
                    INSERT INTO gatherings (id, room_id, name, status, started_at, ended_at, photo_count, summary_sent_at)
                    VALUES ('00000000-0000-0000-0000-00000000000b', '00000000-0000-0000-0000-00000000000a', 'g',
                            'closed', now(), now(), 2, now());
                    INSERT INTO photos (id, gathering_id, room_id, uploader_id, status, source, original_key,
                                        thumb_key, preview_key, content_hash, byte_size, width, height, mime_type,
                                        taken_at, created_at, uploaded_at)
                    SELECT gen_random_uuid(), '00000000-0000-0000-0000-00000000000b',
                           '00000000-0000-0000-0000-00000000000a', '00000000-0000-0000-0000-000000000001', 'ready',
                           source, 'o', 't', 'p', 'hash-' || source, 1, 1, 1, 'image/jpeg', now(), now(), now()
                      FROM (VALUES ('camera'), ('import')) AS s(source);
                    """);
        }

        flyway(url, "6").migrate();
        try (Connection connection = connect(url);
                Statement db = connection.createStatement()) {
            db.execute("""
                    UPDATE users SET recovery_token_hash = 'old-hash-' || id::text;
                    INSERT INTO refresh_tokens (id, user_id, token_hash, expires_at, created_at)
                    VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 't1', now(), now()),
                           (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 't2', now(), now());
                    """);
        }
        flyway(url, "7").migrate();
        try (Connection connection = connect(url);
                Statement db = connection.createStatement()) {
            // Dropped again by V16, values and all.
            db.execute("UPDATE users SET pin_hash = 'dummy', pin_failed_count = 2");
            // Per-person model: room b is covered through its member's active subscription,
            // room c only has an expired one.
            db.execute("""
                    INSERT INTO rooms (id, name, created_by, max_members, created_at)
                    VALUES ('00000000-0000-0000-0000-00000000000c', 'c', '00000000-0000-0000-0000-000000000002', 10, now()),
                           ('00000000-0000-0000-0000-00000000000d', 'd', '00000000-0000-0000-0000-000000000002', 10, now());
                    INSERT INTO room_members (room_id, user_id, joined_at)
                    VALUES ('00000000-0000-0000-0000-00000000000d', '00000000-0000-0000-0000-000000000002', now());
                    INSERT INTO subscriptions (id, user_id, store, product_id, store_ref, status,
                                               current_period_end, created_at, updated_at)
                    VALUES (gen_random_uuid(), '00000000-0000-0000-0000-000000000002', 'app_store', 'm', 'ref-2',
                            'active', now(), now(), now()),
                           (gen_random_uuid(), '00000000-0000-0000-0000-000000000001', 'app_store', 'm', 'ref-1',
                            'expired', now(), now(), now());
                    INSERT INTO subscription_events (id, provider_event_id, type, payload, received_at)
                    VALUES (gen_random_uuid(), 'e1', 'TEST', '{}'::jsonb, now());
                    """);
        }
        flyway(url, "latest").migrate();

        try (Connection connection = connect(url);
                Statement db = connection.createStatement()) {
            assertThat(text(db, "SELECT string_agg(source, ',' ORDER BY source) FROM photos"))
                    .isEqualTo("camera,picker");
            assertThat(text(db, "SELECT string_agg(provider, ',') FROM auth_identities")).isEqualTo("kakao");
            assertThat(text(db, "SELECT string_agg(provider, ',') FROM provider_unlinks")).isEqualTo("kakao");
            assertThat(text(db, "SELECT count(*) FROM users")).isEqualTo("2");
            assertThat(text(db, "SELECT count(*) FROM room_members")).isEqualTo("2");
            // V8: every existing room is free; the one a person's subscription covered gets the grace.
            assertThat(text(db, "SELECT string_agg(name || ':' || plan || ':' || (coverage_ended_at IS NOT NULL), ',' ORDER BY name) FROM rooms"))
                    .isEqualTo("c:free:false,d:free:true,r:free:true");
            assertThat(text(db, "SELECT count(*) FROM subscriptions")).isEqualTo("0");
            assertThat(text(db, "SELECT to_regclass('subscription_events') IS NULL")).isEqualTo("t");
            assertThat(text(db, """
                    SELECT count(*) FROM information_schema.columns
                     WHERE (table_name = 'rooms' AND column_name = 'max_members')
                        OR (table_name = 'subscriptions' AND column_name IN ('user_id', 'store'))
                    """)).isEqualTo("0");
            assertThat(text(db, "SELECT count(*) FROM gatherings WHERE NOT is_event")).isEqualTo("1");
            assertThat(text(db, "SELECT to_regclass('devices') IS NULL")).isEqualTo("t");
            assertThat(text(db, """
                    SELECT count(*) FROM information_schema.columns
                     WHERE column_name LIKE 'notify%'
                        OR column_name IN ('summary_sent_at', 'reminder_sent_at', 'coverage_notice_sent_at',
                                           'apple_refresh_token_enc')
                    """)).isEqualTo("0");
            assertThat(text(db, """
                    SELECT count(*) FROM information_schema.columns
                     WHERE table_name = 'users' AND column_name = 'recovery_token_hash'
                    """)).isEqualTo("0");
            assertThat(text(db, """
                    SELECT count(*) FROM information_schema.columns
                     WHERE table_name = 'users' AND starts_with(column_name, 'pin_')
                    """)).isEqualTo("0");
            // Every existing browser token is its own session.
            assertThat(text(db, "SELECT count(*) FROM refresh_tokens WHERE session_id = id")).isEqualTo("2");
        }
    }

    private static Flyway flyway(String url, String target) {
        return Flyway.configure()
                .dataSource(url, IntegrationTest.POSTGRES.getUsername(), IntegrationTest.POSTGRES.getPassword())
                .target(target)
                .load();
    }

    private static Connection connect(String url) throws SQLException {
        return DriverManager.getConnection(
                url, IntegrationTest.POSTGRES.getUsername(), IntegrationTest.POSTGRES.getPassword());
    }

    private static String text(Statement statement, String sql) throws SQLException {
        try (ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
