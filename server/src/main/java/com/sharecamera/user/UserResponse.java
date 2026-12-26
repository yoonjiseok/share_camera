package com.sharecamera.user;

import java.util.UUID;

/**
 * @param kakaoLinked a Kakao account is linked (needed to create a room)
 */
public record UserResponse(
        UUID id,
        String nickname,
        String profileColor,
        boolean ageConfirmed,
        boolean kakaoLinked) {}
