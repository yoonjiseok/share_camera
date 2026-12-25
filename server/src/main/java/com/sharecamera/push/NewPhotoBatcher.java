package com.sharecamera.push;

import com.sharecamera.common.Db;
import com.sharecamera.config.AppProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Batches "new photo" notifications per gathering (CLAUDE.md: "새 사진(묶어서)"): one push
 * after uploads have paused for the quiet period, or at the latest max-delay after the first
 * photo of the batch, instead of one push per photo.
 *
 * The pending batches live in memory, which is enough while there is one server. A restart
 * drops the unsent batch, which costs one notification and nothing else.
 */
@Component
public class NewPhotoBatcher {

    private static final class Batch {
        final Instant firstAt;
        Instant lastAt;
        final Map<UUID, Integer> countByUploader = new HashMap<>();

        Batch(Instant now) {
            this.firstAt = now;
            this.lastAt = now;
        }
    }

    private final PushNotifier notifier;
    private final Duration quietPeriod;
    private final Duration maxDelay;
    private final Map<UUID, Batch> batches = new HashMap<>();

    public NewPhotoBatcher(PushNotifier notifier, AppProperties properties) {
        this.notifier = notifier;
        this.quietPeriod = properties.push().newPhotoQuietPeriod();
        this.maxDelay = properties.push().newPhotoMaxDelay();
    }

    /** A photo became visible to the room. */
    public synchronized void photoReady(UUID gatheringId, UUID uploaderId, Instant now) {
        Batch batch = batches.computeIfAbsent(gatheringId, id -> new Batch(now));
        batch.lastAt = now;
        batch.countByUploader.merge(uploaderId, 1, Integer::sum);
    }

    @Scheduled(
            initialDelayString = "${app.push.new-photo-flush-interval}",
            fixedDelayString = "${app.push.new-photo-flush-interval}")
    public void run() {
        flush(Db.now());
    }

    /** Sends the batches that are due at {@code now}. @return number of batches sent */
    public synchronized int flush(Instant now) {
        int sent = 0;
        Iterator<Map.Entry<UUID, Batch>> iterator = batches.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Batch> entry = iterator.next();
            Batch batch = entry.getValue();
            boolean quiet = !batch.lastAt.plus(quietPeriod).isAfter(now);
            boolean waitedLongEnough = !batch.firstAt.plus(maxDelay).isAfter(now);
            if (quiet || waitedLongEnough) {
                iterator.remove();
                notifier.newPhotos(entry.getKey(), Map.copyOf(batch.countByUploader));
                sent++;
            }
        }
        return sent;
    }
}
