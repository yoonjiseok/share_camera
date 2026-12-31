package com.sharecamera.report;

import com.sharecamera.config.AppProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Operator alerts, at most one per kind in each interval: the first at once, later ones only
 * counted until the interval is over, and the next one then says how many there were. Counters
 * live in memory (one server).
 */
@Component
public class OperatorAlerts {

    private static final Logger log = LoggerFactory.getLogger(OperatorAlerts.class);

    private record State(Instant quietUntil, int held) {}

    private final OperatorNotifier notifier;
    private final Clock clock;
    private final Duration minInterval;
    private final Map<String, State> states = new HashMap<>();

    public OperatorAlerts(OperatorNotifier notifier, Clock clock, AppProperties properties) {
        this.notifier = notifier;
        this.clock = clock;
        this.minInterval = properties.alerts().minInterval();
    }

    /** Never throws. See {@link OperatorNotifier#alert} for what the values may hold. */
    public void raise(String kind, String message) {
        String text = admit(kind, message);
        if (text != null) {
            send(kind, text);
        }
    }

    /** Like {@link #raise}, without making the caller wait for the webhook. */
    public void raiseInBackground(String kind, String message) {
        String text = admit(kind, message);
        if (text != null) {
            Thread.ofVirtual().start(() -> send(kind, text));
        }
    }

    /** Runs one scheduled job; a run that throws is logged and alerted, not passed on. */
    public void runJob(String name, Runnable job) {
        try {
            job.run();
        } catch (RuntimeException e) {
            log.error("Scheduled job '{}' failed", name, e);
            raise("job:" + name, "예약 작업이 실패했어요: " + e.getClass().getSimpleName());
        }
    }

    /** Forgets what was sent. */
    public synchronized void reset() {
        states.clear();
    }

    /** The text to send now, or null while this kind is quiet. */
    private synchronized String admit(String kind, String message) {
        Instant now = clock.instant();
        State state = states.get(kind);
        if (state != null && now.isBefore(state.quietUntil())) {
            states.put(kind, new State(state.quietUntil(), state.held() + 1));
            return null;
        }
        states.put(kind, new State(now.plus(minInterval), 0));
        return state == null || state.held() == 0
                ? message
                : message + "\n(지난 알림 뒤에 " + state.held() + "번 더 있었어요)";
    }

    private void send(String kind, String text) {
        try {
            notifier.alert(kind, text);
        } catch (RuntimeException e) {
            log.error("Operator alert '{}' could not be sent: {}", kind, e.getClass().getSimpleName());
        }
    }
}
