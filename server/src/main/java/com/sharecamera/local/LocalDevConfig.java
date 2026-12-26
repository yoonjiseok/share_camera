package com.sharecamera.local;

import com.sharecamera.auth.KakaoLoginClient;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

/**
 * Local browser preview only. Active solely with the "local" Spring profile.
 * NEVER enable this profile on a deployed server: it lets anyone log in as any user.
 */
@Configuration
@Profile("local")
public class LocalDevConfig {

    private static final String DEV_PREFIX = "dev:";

    /** Accepts codes of the form "dev:{name}" instead of calling Kakao. */
    @Bean
    @Primary
    KakaoLoginClient devKakaoLoginClient() {
        return (code, redirectUri) -> {
            if (code.startsWith(DEV_PREFIX) && code.length() > DEV_PREFIX.length()) {
                return code;
            }
            throw new ApiException(ErrorCode.UNAUTHORIZED, "로그인하지 못했어요.");
        };
    }
}
