package com.sharecamera.user;

import java.util.UUID;

/**
 * The caller's own {@link UserResponse}, plus what only they are told.
 *
 * @param otherSessionCount live sessions other than the one asking (other signed-in browsers)
 */
public record MeResponse(
        UUID id,
        String nickname,
        String profileColor,
        boolean ageConfirmed,
        boolean kakaoLinked,
        int otherSessionCount) {}
