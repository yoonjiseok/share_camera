package com.sharecamera.config;

import java.time.Duration;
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
        Jobs jobs) {

    public record Auth(
            String jwtSecret,
            Duration accessTokenTtl,
            Duration refreshTokenTtl,
            Kakao kakao,
            Apple apple) {}

    public record Kakao(String appId, String tokenInfoUrl) {}

    public record Apple(String clientId, String issuer, String jwksUrl) {}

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

    public record Push(
            String fcmCredentialsJson,
            Duration newPhotoQuietPeriod,
            Duration newPhotoMaxDelay,
            Duration newPhotoFlushInterval) {}

    public record Subscription(
            int priceKrw,
            Duration grace,
            Duration periodEndSlack,
            Duration transitionCheckInterval,
            String revenuecatWebhookAuth) {}

    public record Report(String operatorWebhookUrl) {}

    public record Jobs(String dailyCron, String dailyZone) {}
}
