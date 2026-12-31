package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.backup.DbExportJob;
import com.sharecamera.storage.StorageDeletionJob;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.core.sync.RequestBody;

/**
 * The beta-period database export. pg_dump itself is not available in the test environment:
 * a small script stands in for it, so what is tested is everything around it (upload,
 * rotation through the deletion queue, failure handling). Configured: prefix db-exports/,
 * the 14 most recent dumps are kept.
 */
class DbExportTest extends IntegrationTest {

    @Autowired
    DbExportJob exportJob;

    @Autowired
    StorageDeletionJob storageDeletionJob;

    @TempDir
    Path tempDir;

    @BeforeEach
    void emptyExportFolder() {
        for (String key : exportKeys()) {
            S3.deleteObject(b -> b.bucket(BUCKET).key(key));
        }
        jdbc.sql("DELETE FROM storage_deletions WHERE object_key LIKE 'db-exports/%'").update();
    }

    @Test
    void theDumpIsUploadedUnderItsOwnPrefix() throws Exception {
        Path fakePgDump = script("""
                #!/bin/sh
                # Stands in for pg_dump: writes its arguments (never the password) to the --file target.
                for arg in "$@"; do
                  case "$arg" in --file=*) out="${arg#--file=}" ;; esac
                done
                echo "args: $*" > "$out"
                echo "password-in-env: ${PGPASSWORD:+yes}" >> "$out"
                """);

        String key = exportJob.export(Instant.parse("2026-12-25T03:30:00Z"), fakePgDump.toString());

        assertThat(key).isEqualTo("db-exports/sharecamera-20261225T033000Z.dump");
        String content = S3.getObjectAsBytes(b -> b.bucket(BUCKET).key(key)).asString(StandardCharsets.UTF_8);
        assertThat(content)
                .contains("--host=" + POSTGRES.getHost())
                .contains("--port=" + POSTGRES.getMappedPort(5432))
                .contains("--username=" + POSTGRES.getUsername())
                .contains("--dbname=" + POSTGRES.getDatabaseName())
                .contains("--format=custom")
                .contains("--no-password")
                // The password is passed through the environment, not on the command line.
                .contains("password-in-env: yes");
    }

    @Test
    void aMissingOrFailingPgDumpIsReportedWithoutThrowingAndUploadsNothing() throws Exception {
        assertThat(exportJob.export(Instant.now(), tempDir.resolve("no-such-pg_dump").toString())).isNull();

        Path failing = script("""
                #!/bin/sh
                exit 3
                """);
        assertThat(exportJob.export(Instant.now(), failing.toString())).isNull();

        // Exit status 0 but nothing written is not a dump either.
        Path empty = script("""
                #!/bin/sh
                exit 0
                """);
        assertThat(exportJob.export(Instant.now(), empty.toString())).isNull();
        assertThat(exportKeys()).isEmpty();
        // One alert for the three failures: the rest are only counted until the interval is over.
        assertThat(operatorNotices.alerts).extracting(alert -> alert.kind()).containsExactly("db-export");
    }

    @Test
    void onlyTheOldestDumpsBeyondTheKeptNumberAreQueuedAndNeverAPhoto() throws Exception {
        Session owner = newUser("방장");
        String photoId = uploadPhoto(owner, startGathering(owner, createRoom(owner, "우리 방"))).get("id").asText();
        Instant day = Instant.parse("2026-11-01T03:30:00Z");
        for (int i = 0; i < 16; i++) {
            putDump(day.plus(Duration.ofDays(i)));
        }

        assertThat(exportJob.rotate(Instant.now())).isEqualTo(2);

        assertThat(queuedExportKeys())
                .containsExactly("db-exports/sharecamera-20261101T033000Z.dump", "db-exports/sharecamera-20261102T033000Z.dump");
        assertThat(queuedDeletions(photoId)).isZero();
        // A second run queues nothing twice.
        assertThat(exportJob.rotate(Instant.now())).isZero();

        // The storage deletion job is what actually deletes them.
        storageDeletionJob.deleteDue(Instant.now().plusSeconds(1));
        assertThat(exportKeys()).hasSize(14).doesNotContain("db-exports/sharecamera-20261101T033000Z.dump");
        assertThat(objectExists((String) photoRow(photoId).get("original_key"))).isTrue();
    }

    private Path script(String content) throws Exception {
        Path file = Files.createTempFile(tempDir, "fake-pg-dump-", ".sh");
        Files.writeString(file, content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private void putDump(Instant at) {
        String stamp = at.toString().replace("-", "").replace(":", "");
        S3.putObject(
                b -> b.bucket(BUCKET).key("db-exports/sharecamera-" + stamp + ".dump"), RequestBody.fromString("dummy"));
    }

    private List<String> exportKeys() {
        return S3.listObjectsV2(b -> b.bucket(BUCKET).prefix("db-exports/")).contents().stream()
                .map(o -> o.key())
                .sorted()
                .toList();
    }

    private List<String> queuedExportKeys() {
        return jdbc.sql("""
                        SELECT object_key FROM storage_deletions
                         WHERE object_key LIKE 'db-exports/%' AND reason = 'db_export_rotated'
                         ORDER BY object_key
                        """)
                .query(String.class)
                .list();
    }
}
