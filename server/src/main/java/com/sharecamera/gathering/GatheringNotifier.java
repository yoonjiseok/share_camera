package com.sharecamera.gathering;

import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Hook point for the "gathering started" push notification to room members.
 * Intentionally does nothing yet: FCM is integrated in a later phase.
 */
@Component
public class GatheringNotifier {

    public void gatheringStarted(GatheringResponse gathering, UUID startedBy) {
        // No-op for now.
    }
}
