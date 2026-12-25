package com.sharecamera.user;

import java.util.UUID;

public record UserResponse(UUID id, String nickname, String profileColor, boolean ageConfirmed) {}
