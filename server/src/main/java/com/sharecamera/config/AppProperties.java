package com.sharecamera.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration. The "hypothesis values" from CLAUDE.md (limits, retention periods,
 * caps, ...) live here so they can be tuned without code changes.
 */
@ConfigurationProperties("app")
public record AppProperties(
        Auth auth,
        Room room,
        Moderation moderation,
        Invite invite,
        Gathering gathering,
        Limit limit,
        Storage storage,
        Prepaid prepaid,
        Subscription subscription,
        Report report,
        Jobs jobs,
        Backup backup,
        RateLimit rateLimit,
        Cors cors,
        Http http,
        Price price,
        Refund refund,
        Video video,
        SessionCap session,
        Alerts alerts,
        Health health,
        Admin admin) {

    /**
     * @param token bearer token of the operator API; unset or shorter than 32 characters
     *     leaves that API off
     * @param failures failed attempts one address may make in a window
     */
    public record Admin(String token, Rule failures) {}

    /** @param minInterval at most one operator alert of a kind in this time */
    public record Alerts(Duration minInterval) {}

    /** @param timeout the database has this long to answer the health check */
    public record Health(Duration timeout) {}

    public record Auth(
            String jwtSecret,
            Duration accessTokenTtl,
            Duration refreshTokenTtl,
            Duration refreshReuseGrace,
            Kakao kakao,
            Unlink unlink) {}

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

    /** @param maxPerUser live sessions one participant may have (browsers signed in at once) */
    public record SessionCap(int maxPerUser) {}

    /**
     * Member caps of free and subscribed rooms; a prepaid room's follows its tier.
     *
     * @param memberPreviewSize members listed in a room's detail; the rest are paged
     */
    public record Room(int freeMaxMembers, int subscriptionMaxMembers, int memberPreviewSize) {}

    /**
     * The room creator's tools.
     *
     * @param maxPhotosPerRequest photo ids one removal call may name
     * @param removalBatchSize photos removed per transaction when all of one person's go
     */
    public record Moderation(int maxPhotosPerRequest, int removalBatchSize) {}

    /**
     * @param maxPhotos safety cap of a prepaid room
     * @param maxPhotosPerUploader safety cap per participant of a prepaid room
     * @param uploadDaysBefore uploads open at the start of this day before the event
     * @param uploadDaysAfter and close at the end of this day after it
     * @param retention how long photos are kept after the upload period
     * @param deletionNotice how long before that the banner is shown
     * @param maxEventDaysAhead how far after today an event date may be set
     */
    public record Prepaid(
            int smallMaxMembers,
            int mediumMaxMembers,
            int largeMaxMembers,
            int maxPhotos,
            int maxPhotosPerUploader,
            int uploadDaysBefore,
            int uploadDaysAfter,
            Duration retention,
            Duration deletionNotice,
            int maxEventDaysAhead) {}

    /**
     * Videos, taken in prepaid rooms only.
     *
     * @param maxDuration longest video, as the browser declares it
     * @param maxBytes largest video file
     * @param perUploader videos one participant may have in one room
     * @param smallRoomBytes video bytes a small-tier room takes in all; likewise medium, large
     * @param mimeTypes accepted types of the video file
     * @param partSize size of every uploaded part but the last one (at least 5 MiB)
     * @param playbackUrlTtl lifetime of a playback address
     * @param maxPartAddresses part addresses one call may ask for
     */
    public record Video(
            Duration maxDuration,
            long maxBytes,
            int perUploader,
            long smallRoomBytes,
            long mediumRoomBytes,
            long largeRoomBytes,
            List<String> mimeTypes,
            int partSize,
            Duration playbackUrlTtl,
            int maxPartAddresses) {}

    /** KRW, VAT included: the prepaid tiers, and a month of a room's subscription. */
    public record Price(int prepaidSmall, int prepaidMedium, int prepaidLarge, int subscriptionMonthly) {}

    /**
     * @param subscriptionWindow how long after paying an unused subscription period can be refunded
     * @param grace how long after a room's first refund the free retention leaves its photos
     */
    public record Refund(Duration subscriptionWindow, Duration grace) {}

    public record Invite(Duration expiry, String baseUrl) {}

    public record Gathering(Duration autoCloseAfter, Duration autoCloseCheckInterval, Duration importWindow) {}

    public record Limit(
            int freePhotosPerGathering,
            int freeGatheringStartsPerDay,
            Duration lockedRetention,
            Duration freeRetention,
            Duration deletionNotice,
            Duration pendingRetention,
            Duration pendingCountedFor,
            int approachingAt,
            int maxPendingPerUploader,
            int maxPendingPerRoom) {}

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
            Duration deletionInterval,
            long maxOriginalBytes,
            long maxThumbBytes,
            long maxPreviewBytes,
            Duration apiCallAttemptTimeout,
            Duration apiCallTimeout,
            Duration longCallTimeout) {}

    /**
     * @param grace how long a room whose subscription ended keeps its photos
     * @param periodEndSlack how long past the paid period a subscription still counts
     */
    public record Subscription(Duration grace, Duration periodEndSlack, Duration transitionCheckInterval) {}

    public record Report(String operatorWebhookUrl) {}

    /** @param historyRetention how long dead refresh tokens and finished file deletions are kept */
    public record Jobs(String dailyCron, String dailyZone, Duration historyRetention) {}

    public record Http(int maxBodyBytes) {}

    /** Beta-period daily export of the whole database to the storage bucket. */
    public record Backup(boolean enabled, String cron, String prefix, int keep, String pgDumpPath) {}

    /**
     * @param trustedProxy true only when our own reverse proxy is in front and appends the
     *     client's address to X-Forwarded-For
     */
    public record RateLimit(
            boolean trustedProxy,
            Rule guestJoin,
            Rule kakaoLogin,
            Rule uploadStart,
            Rule report,
            Rule uploadParts,
            Rule uploadComplete,
            Rule logoutOthers) {}

    /** At most {@code max} calls per key in each window. */
    public record Rule(int max, Duration window) {}

    /** @param allowedOrigins origins other than our own that may call with credentials */
    public record Cors(List<String> allowedOrigins) {}
}
