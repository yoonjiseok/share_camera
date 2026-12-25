package com.sharecamera.gathering;

import com.sharecamera.push.PushNotifier;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Sends the "gathering started" push to the room's other members. */
@Component
public class GatheringNotifier {

    private final PushNotifier pushNotifier;

    public GatheringNotifier(PushNotifier pushNotifier) {
        this.pushNotifier = pushNotifier;
    }

    public void gatheringStarted(GatheringResponse gathering, UUID startedBy) {
        pushNotifier.gatheringStarted(gathering.roomId(), gathering.id(), startedBy);
    }
}
