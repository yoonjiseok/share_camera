package com.sharecamera.gathering;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Once a day at the daytime push slot, nudges the rooms that have not met for a while. */
@Component
public class GatheringReminderJob {

    private final GatheringNotifier gatheringNotifier;

    public GatheringReminderJob(GatheringNotifier gatheringNotifier) {
        this.gatheringNotifier = gatheringNotifier;
    }

    @Scheduled(cron = "${app.jobs.daytime-push-cron}", zone = "${app.jobs.daily-zone}")
    public void run() {
        gatheringNotifier.sendDueReminders();
    }
}
