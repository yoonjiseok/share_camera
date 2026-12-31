package com.sharecamera.room;

import com.sharecamera.report.OperatorAlerts;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every few minutes, finishes room deletions that were cut off midway. */
@Component
public class RoomDeletionJob {

    private final RoomDeletionService deletionService;

    private final OperatorAlerts alerts;

    public RoomDeletionJob(RoomDeletionService deletionService, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.deletionService = deletionService;
    }

    @Scheduled(
            initialDelayString = "${app.gathering.auto-close-check-interval}",
            fixedDelayString = "${app.gathering.auto-close-check-interval}")
    public void run() {
        alerts.runJob("room deletion", () -> {
            int failed = deletionService.finishUnfinished();
            if (failed > 0) {
                alerts.raise("job-items:room deletion", "방 삭제 마무리에서 " + failed + "건이 실패했어요. 서버 로그를 확인해 주세요.");
            }
        });
    }
}
