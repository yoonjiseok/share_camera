package com.sharecamera.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration. The "hypothesis values" from CLAUDE.md (limits, retention periods,
 * price, ...) live here so they can be tuned without code changes.
 */
@ConfigurationProperties("app")
public record AppProperties(
        Auth auth,
        Pin pin,
        Room room,
        Invite invite,
        Gathering gathering,
        Limit limit,
        Storage storage,
        Subscription subscription,
        Report report,
        Jobs jobs,
        Backup backup,
        RateLimit rateLimit,
        Cors cors) {

    public record Auth(
            String jwtSecret, Duration accessTokenTtl, Duration refreshTokenTtl, Kakao kakao, Unlink unlink) {}

    /**
     * @param clientId the Kakao app's REST API key
     * @param clientSecret optional: only when the Kakao app has one switched on
     * @param adminKey optional; without it Kakao accounts are not unlinked on withdrawal
     */
    public record Kakao(
            String clientId,
            String clientSecret,
            String tokenUrl,
            String tokenInfoUrl,
            String adminKey,
            String unlinkUrl) {}

    /** Retrying provider unlink calls that failed at withdrawal. */
    public record Unlink(Duration retryInterval, Duration giveUpAfter) {}

    /**
     * The 6-digit password.
     *
     * @param iterations PBKDF2 rounds for new hashes; stored hashes keep their own
     * @param maxFailures wrong passwords in a row after which recovery is locked
     */
    public record Pin(int iterations, int maxFailures, Duration lockout) {}

    public record Room(int maxMembers) {}

    public record Invite(Duration expiry, String baseUrl) {}

    public record Gathering(Duration autoCloseAfter, Duration autoCloseCheckInterval, Duration importWindow) {}

    public record Limit(
            int freePhotosPerGathering,
            Duration lockedRetention,
            Duration freeRetention,
            Duration deletionNotice,
            Duration pendingRetention,
            int approachingAt) {}

    public record Storage(
            String endpoint,
            String publicEndpoint,
            String region,
            String bucket,
            String accessKeyId,
            String secretAccessKey,
            Duration uploadUrlTtl,
            Duration viewUrlTtl,
            Duration originalUrlTtl,
            Duration deletionInterval) {}

    /**
     * @param revenuecatApiKey optional RevenueCat secret API key (REST API v1); without it
     *     subscriptions are not reconciled
     * @param grace how long a room that stopped being a subscribed room keeps its photos
     * @param reconcileLapsedWindow how long after the paid period ended an expired
     *     subscription is still re-checked
     */
    public record Subscription(
            int priceKrw,
            Duration grace,
            Duration periodEndSlack,
            Duration transitionCheckInterval,
            String revenuecatWebhookAuth,
            String revenuecatApiKey,
            String revenuecatApiUrl,
            Duration reconcileInterval,
            Duration reconcileLapsedWindow) {}

    public record Report(String operatorWebhookUrl) {}

    public record Jobs(String dailyCron, String dailyZone) {}

    /** Beta-period daily export of the whole database to the storage bucket. */
    public record Backup(boolean enabled, String cron, String prefix, int keep, String pgDumpPath) {}

    /**
     * @param trustedProxy true only when our own reverse proxy is in front and appends the
     *     client's address to X-Forwarded-For
     */
    public record RateLimit(
            boolean trustedProxy, Rule guestJoin, Rule recovery, Rule recoveryMembers, Rule kakaoLogin, Rule uploadStart, Rule report) {}

    /** At most {@code max} calls per key in each window. */
    public record Rule(int max, Duration window) {}

    /** @param allowedOrigins origins other than our own that may call with credentials */
    public record Cors(List<String> allowedOrigins) {}
}
