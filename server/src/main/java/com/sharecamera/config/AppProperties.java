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
        Room room,
        Invite invite,
        Gathering gathering,
        Limit limit,
        Storage storage,
        Push push,
        Subscription subscription,
        Report report,
        Jobs jobs,
        Links links,
        Backup backup) {

    public record Auth(
            String jwtSecret,
            Duration accessTokenTtl,
            Duration refreshTokenTtl,
            Kakao kakao,
            Apple apple,
            Unlink unlink) {}

    /** @param adminKey optional; without it Kakao accounts are not unlinked on withdrawal */
    public record Kakao(String appId, String tokenInfoUrl, String adminKey, String unlinkUrl) {}

    /**
     * teamId, keyId, privateKey and tokenEncryptionKey are optional as a group: without all
     * four, Apple refresh tokens are neither obtained nor revoked.
     *
     * @param privateKey PEM text of the "Sign in with Apple" key (.p8 content)
     * @param tokenEncryptionKey base64 of 32 random bytes; encrypts stored refresh tokens
     */
    public record Apple(
            String clientId,
            String issuer,
            String jwksUrl,
            String teamId,
            String keyId,
            String privateKey,
            String tokenEncryptionKey,
            String tokenUrl,
            String revokeUrl) {}

    /** Retrying provider unlink calls that failed at withdrawal. */
    public record Unlink(Duration retryInterval, Duration giveUpAfter) {}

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
     * @param quietStart start of the nightly window (HH:mm in quietZone) in which pushes that
     *     can wait are held back
     * @param quietEnd end of that window; a gathering summary held back is sent from here on
     * @param summaryMaxDelay a summary that could not be sent within this long after the
     *     gathering ended is dropped
     * @param reminderAfter a room is nudged when its last gathering ended this long ago
     */
    public record Push(
            String fcmCredentialsJson,
            Duration newPhotoQuietPeriod,
            Duration newPhotoMaxDelay,
            Duration newPhotoFlushInterval,
            String quietStart,
            String quietEnd,
            String quietZone,
            Duration summaryMaxDelay,
            Duration reminderAfter) {}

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

    /**
     * @param dailyCron the nightly clean-up; it sends no pushes
     * @param daytimePushCron when the once-a-day pushes go out (deletion notices, the nudge to
     *     meet again); must lie outside the push quiet hours
     */
    public record Jobs(String dailyCron, String daytimePushCron, String dailyZone) {}

    /**
     * The invite landing page and the app link files served on the invite host. Every value
     * is optional: an unset store URL hides its button, and an association file whose values
     * are missing answers 404.
     */
    public record Links(
            String appStoreUrl,
            String playStoreUrl,
            String appScheme,
            String iosTeamId,
            String iosBundleId,
            String androidPackage,
            List<String> androidCertFingerprints) {}

    /** Beta-period daily export of the whole database to the storage bucket. */
    public record Backup(boolean enabled, String cron, String prefix, int keep, String pgDumpPath) {}
}
