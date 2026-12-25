package com.sharecamera.push;

import com.sharecamera.config.AppProperties;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/**
 * The hours of the night in which pushes that can wait are not sent. The window may cross
 * midnight (22:00 to 09:00); the same start and end means there are no quiet hours.
 */
@Component
public class QuietHours {

    private final LocalTime start;
    private final LocalTime end;
    private final ZoneId zone;

    public QuietHours(AppProperties properties) {
        this.start = LocalTime.parse(properties.push().quietStart());
        this.end = LocalTime.parse(properties.push().quietEnd());
        this.zone = ZoneId.of(properties.push().quietZone());
    }

    /** Whether {@code at} lies in the window: from the start, up to but not including the end. */
    public boolean contains(Instant at) {
        LocalTime time = at.atZone(zone).toLocalTime();
        if (start.isBefore(end)) {
            return !time.isBefore(start) && time.isBefore(end);
        }
        return !start.equals(end) && (!time.isBefore(start) || time.isBefore(end));
    }
}
