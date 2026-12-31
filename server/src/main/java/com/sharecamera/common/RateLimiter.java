package com.sharecamera.common;

import com.sharecamera.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Fixed-window limits for calls that need no login or are cheap to abuse (CLAUDE.md: "참여,
 * 업로드 시작, 신고에 횟수 제한을 건다"). Counters live in memory, which is enough while there
 * is one server; a restart forgets them.
 */
@Component
public class RateLimiter {

    private static final int PRUNE_EVERY = 1000;

    private record Window(Instant end, int count) {}

    private final Clock clock;
    private final AppProperties.RateLimit config;
    private final Map<String, Window> windows = new HashMap<>();
    private int calls;

    public RateLimiter(Clock clock, AppProperties properties) {
        this.clock = clock;
        this.config = properties.rateLimit();
    }

    public void guestJoin(HttpServletRequest request) {
        check("join:" + clientAddress(request), config.guestJoin());
    }

    public void kakaoLogin(HttpServletRequest request) {
        check("kakao:" + clientAddress(request), config.kakaoLogin());
    }

    public void uploadStart(UUID userId) {
        check("upload:" + userId, config.uploadStart());
    }

    public void uploadComplete(UUID userId) {
        check("complete:" + userId, config.uploadComplete());
    }

    public void uploadParts(UUID userId) {
        check("parts:" + userId, config.uploadParts());
    }

    public void report(UUID userId) {
        check("report:" + userId, config.report());
    }

    public void logoutOthers(UUID userId) {
        check("logout-others:" + userId, config.logoutOthers());
    }

    /** Whether this address has used up its failed attempts on the admin API. */
    public synchronized boolean adminBlocked(String address, AppProperties.Rule rule) {
        Window window = windows.get("admin:" + address);
        return window != null && window.end().isAfter(clock.instant()) && window.count() >= rule.max();
    }

    /** Counts a failed attempt; only failures are counted. */
    public synchronized void adminFailed(String address, AppProperties.Rule rule) {
        if (!adminBlocked(address, rule)) {
            check("admin:" + address, rule);
        }
    }

    /** Forgets every counter. */
    public synchronized void reset() {
        windows.clear();
    }

    private synchronized void check(String key, AppProperties.Rule rule) {
        Instant now = clock.instant();
        if (++calls % PRUNE_EVERY == 0) {
            windows.values().removeIf(window -> !window.end().isAfter(now));
        }
        Window window = windows.get(key);
        if (window == null || !window.end().isAfter(now)) {
            window = new Window(now.plus(rule.window()), 0);
        }
        if (window.count() >= rule.max()) {
            throw new ApiException(ErrorCode.RATE_LIMITED, "요청이 너무 많아요. 잠시 후 다시 시도해 주세요.");
        }
        windows.put(key, new Window(window.end(), window.count() + 1));
    }

    /**
     * The connection's address. X-Forwarded-For is client-written and only believed when a
     * setting says our own reverse proxy is in front; then its last entry is the one that
     * proxy appended.
     */
    private String clientAddress(HttpServletRequest request) {
        if (config.trustedProxy()) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null) {
                String last = forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
                if (!last.isEmpty()) {
                    return last;
                }
            }
        }
        return request.getRemoteAddr();
    }
}
