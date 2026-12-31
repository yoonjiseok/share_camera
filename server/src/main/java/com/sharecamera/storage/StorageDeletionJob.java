package com.sharecamera.storage;

import com.sharecamera.common.Db;
import com.sharecamera.photo.PhotoRemover;
import com.sharecamera.report.OperatorAlerts;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Hourly: deletes the files queued in storage_deletions from the storage.
 * This is the only place that deletes files, and it deletes only keys that are in the
 * queue, due, and not yet done. A failed deletion stays queued and is retried next run.
 * A row with an upload id also aborts that unfinished multipart upload of the key. A row for
 * an upload that no photo took (reason unused_upload) only aborts it: the key may hold the
 * file of another upload that a photo did take.
 */
@Component
public class StorageDeletionJob {

    private static final Logger log = LoggerFactory.getLogger(StorageDeletionJob.class);
    private static final int BATCH_SIZE = 500;
    private static final int MAX_BATCHES_PER_RUN = 20;

    private record Queued(UUID id, String objectKey, String uploadId, String reason) {}

    private final JdbcClient jdbc;
    private final PhotoStorage storage;

    private final OperatorAlerts alerts;

    public StorageDeletionJob(JdbcClient jdbc, PhotoStorage storage, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.storage = storage;
    }

    @Scheduled(
            initialDelayString = "${app.storage.deletion-interval}",
            fixedDelayString = "${app.storage.deletion-interval}")
    public void run() {
        alerts.runJob("storage deletion", this::deleteQueued);
    }

    private void deleteQueued() {
        int deleted = deleteDue(Db.now());
        if (deleted > 0) {
            log.info("Deleted {} file(s) from storage", deleted);
        }
    }

    /** @return number of files deleted */
    public int deleteDue(Instant now) {
        int deleted = 0;
        for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
            List<Queued> due = jdbc.sql("""
                            SELECT id, object_key, upload_id, reason FROM storage_deletions
                             WHERE done_at IS NULL AND due_at <= :now
                             ORDER BY due_at, id
                             LIMIT :limit
                            """)
                    .param("now", Db.ts(now))
                    .param("limit", BATCH_SIZE)
                    .query((rs, n) -> new Queued(
                                    Db.uuid(rs, "id"),
                                    rs.getString("object_key"),
                                    rs.getString("upload_id"),
                                    rs.getString("reason")))
                    .list();
            int deletedInBatch = 0;
            for (Queued queued : due) {
                try {
                    if (queued.uploadId() != null) {
                        storage.abortMultipart(queued.objectKey(), queued.uploadId());
                    }
                    if (!PhotoRemover.REASON_UNUSED_UPLOAD.equals(queued.reason())) {
                        storage.delete(queued.objectKey());
                    }
                } catch (RuntimeException e) {
                    log.warn("Storage deletion {} failed: {}", queued.id(), e.getClass().getSimpleName());
                    continue;
                }
                jdbc.sql("UPDATE storage_deletions SET done_at = :now WHERE id = :id AND done_at IS NULL")
                        .param("now", Db.ts(Db.now()))
                        .param("id", queued.id())
                        .update();
                deletedInBatch++;
            }
            deleted += deletedInBatch;
            // Stop when the queue is drained, or when nothing in this batch could be deleted.
            if (due.size() < BATCH_SIZE || deletedInBatch == 0) {
                break;
            }
        }
        return deleted;
    }
}
