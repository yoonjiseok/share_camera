package com.sharecamera.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Typed configuration. The "hypothesis values" from CLAUDE.md (room max members,
 * invite expiry, gathering auto close) live here so they can be tuned without code changes.
 */
@ConfigurationProperties("app")
public record AppProperties(Auth auth, Room room, Invite invite, Gathering gathering) {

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

    public record Gathering(Duration autoCloseAfter, Duration autoCloseCheckInterval) {}
}
