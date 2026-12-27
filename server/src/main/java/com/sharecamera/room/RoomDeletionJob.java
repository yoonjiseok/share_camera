package com.sharecamera.room;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every few minutes, finishes room deletions that were cut off midway. */
@Component
public class RoomDeletionJob {

    private final RoomDeletionService deletionService;

    public RoomDeletionJob(RoomDeletionService deletionService) {
        this.deletionService = deletionService;
    }

    @Scheduled(
            initialDelayString = "${app.gathering.auto-close-check-interval}",
            fixedDelayString = "${app.gathering.auto-close-check-interval}")
    public void run() {
        deletionService.finishUnfinished();
    }
}
