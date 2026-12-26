package com.sharecamera.user;

import java.util.UUID;

/**
 * @param kakaoLinked a Kakao account is linked (needed to create a room)
 * @param hasPin a password for coming back on another device is set
 */
public record UserResponse(
        UUID id,
        String nickname,
        String profileColor,
        boolean ageConfirmed,
        boolean kakaoLinked,
        boolean hasPin) {}
