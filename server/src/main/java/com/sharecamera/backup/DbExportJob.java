package com.sharecamera.backup;

import com.sharecamera.common.Db;
import com.sharecamera.common.UuidV7;
import com.sharecamera.config.AppProperties;
import com.sharecamera.report.OperatorAlerts;
import com.sharecamera.storage.PhotoStorage;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * CLAUDE.md "정기 작업": during the beta, the whole database is exported daily and put into
 * the storage. Off unless app.backup.enabled is set.
 *
 * Runs pg_dump (custom format) into a temporary file, uploads it to the private bucket under
 * its own prefix, and queues all but the most recent dumps in storage_deletions, so that
 * here too the storage deletion job is the only code that deletes files. Only keys under
 * the export prefix are ever queued.
 *
 * A dump contains everything the database holds (login identifiers included); it must stay
 * in the private bucket. A failure is logged loudly and never stops the server.
 */
@Component
public class DbExportJob {

    public static final String REASON_ROTATED = "db_export_rotated";

    private static final Logger log = LoggerFactory.getLogger(DbExportJob.class);
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final long DUMP_TIMEOUT_MINUTES = 30;

    private final JdbcClient jdbc;
    private final PhotoStorage storage;
    private final AppProperties.Backup config;
    private final String jdbcUrl;
    private final String dbUsername;
    private final String dbPassword;
    private final OperatorAlerts alerts;

    public DbExportJob(
            JdbcClient jdbc,
            PhotoStorage storage,
            AppProperties properties,
            @Value("${spring.datasource.url}") String jdbcUrl,
            @Value("${spring.datasource.username}") String dbUsername,
            @Value("${spring.datasource.password}") String dbPassword,
            OperatorAlerts alerts) {
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.storage = storage;
        this.config = properties.backup();
        this.jdbcUrl = jdbcUrl;
        this.dbUsername = dbUsername;
        this.dbPassword = dbPassword;
    }

    @Scheduled(cron = "${app.backup.cron}", zone = "${app.jobs.daily-zone}")
    public void run() {
        if (!config.enabled()) {
            return;
        }
        alerts.runJob("database export", () -> export(Db.now(), config.pgDumpPath()));
    }

    /**
     * @param pgDump the pg_dump executable (a parameter so a test can stand in for it)
     * @return the key of the uploaded dump, or null when the export failed
     */
    public String export(Instant now, String pgDump) {
        Path file = null;
        try {
            file = Files.createTempFile("sharecamera-export-", ".dump");
            if (!dump(pgDump, file)) {
                alertFailed("pg_dump");
                return null;
            }
            String key = prefix() + "sharecamera-" + STAMP.format(now) + ".dump";
            storage.upload(key, file);
            log.info("Database export uploaded: {} ({} bytes)", key, Files.size(file));
            int queued = rotate(now);
            if (queued > 0) {
                log.info("Database export: {} old dump(s) queued for deletion", queued);
            }
            return key;
        } catch (IOException | RuntimeException e) {
            log.error("DATABASE EXPORT FAILED: {}", e.getClass().getSimpleName(), e);
            alertFailed(e.getClass().getSimpleName());
            return null;
        } finally {
            if (file != null) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    log.warn("Could not delete the temporary export file");
                }
            }
        }
    }

    private void alertFailed(String what) {
        alerts.raise("db-export", "DB 내보내기가 실패했어요 (" + what + "). 서버 로그를 확인해 주세요.");
    }

    /**
     * Queues every dump except the newest {@code keep} for deletion. Dump keys carry a UTC
     * timestamp, so their lexicographic order is their age order.
     *
     * @return number of dumps newly queued
     */
    public int rotate(Instant now) {
        String prefix = prefix();
        List<String> keys = new ArrayList<>(storage.listKeys(prefix));
        keys.sort(null);
        int surplus = keys.size() - Math.max(1, config.keep());
        int queued = 0;
        for (int i = 0; i < surplus; i++) {
            String key = keys.get(i);
            // Backstop: nothing outside the export prefix is ever queued from here.
            if (!key.startsWith(prefix)) {
                continue;
            }
            queued += jdbc.sql("""
                            INSERT INTO storage_deletions (id, object_key, reason, due_at, created_at)
                            SELECT :id, :key, :reason, :now, :now
                             WHERE NOT EXISTS (SELECT 1 FROM storage_deletions WHERE object_key = :key)
                            """)
                    .param("id", UuidV7.generate())
                    .param("key", key)
                    .param("reason", REASON_ROTATED)
                    .param("now", Db.ts(now))
                    .update();
        }
        return queued;
    }

    private boolean dump(String pgDump, Path file) throws IOException {
        // "jdbc:postgresql://host:port/db?params" parses as a URI once the "jdbc:" is cut off.
        URI uri = URI.create(jdbcUrl.substring("jdbc:".length()));
        String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        ProcessBuilder builder = new ProcessBuilder(
                pgDump,
                "--host=" + uri.getHost(),
                "--port=" + (uri.getPort() < 0 ? 5432 : uri.getPort()),
                "--username=" + dbUsername,
                "--dbname=" + database,
                "--format=custom",
                "--no-owner",
                "--no-password",
                "--file=" + file);
        // The password goes through the environment, never the command line.
        builder.environment().put("PGPASSWORD", dbPassword);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            log.error(
                    "DATABASE EXPORT FAILED: could not start '{}'. Is the PostgreSQL client installed in this image?",
                    pgDump);
            return false;
        }
        try {
            if (!process.waitFor(DUMP_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                log.error("DATABASE EXPORT FAILED: pg_dump did not finish within {} minutes", DUMP_TIMEOUT_MINUTES);
                return false;
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            log.error("DATABASE EXPORT FAILED: interrupted");
            return false;
        }
        if (process.exitValue() != 0 || Files.size(file) == 0) {
            log.error("DATABASE EXPORT FAILED: pg_dump exited with status {}", process.exitValue());
            return false;
        }
        return true;
    }

    private String prefix() {
        String prefix = config.prefix() == null ? "" : config.prefix().strip();
        // Rotation queues files under this prefix for deletion: it must never cover the photos.
        if (prefix.isEmpty() || prefix.equals("/") || prefix.startsWith("photos")) {
            throw new IllegalStateException("app.backup.prefix must be a folder of its own, e.g. db-exports/");
        }
        return prefix.endsWith("/") ? prefix : prefix + "/";
    }
}
