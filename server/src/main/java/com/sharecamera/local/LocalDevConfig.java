package com.sharecamera.local;

import com.sharecamera.auth.AuthProvider;
import com.sharecamera.auth.SocialTokenVerifier;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Local browser preview only. Active solely with the "local" Spring profile.
 * NEVER enable this profile on a deployed server: it lets anyone log in as any user.
 */
@Configuration
@Profile("local")
public class LocalDevConfig implements WebMvcConfigurer {

    private static final String DEV_PREFIX = "dev:";

    /** Accepts tokens of the form "dev:{name}" instead of calling Kakao or Apple. */
    @Bean
    @Primary
    SocialTokenVerifier devSocialTokenVerifier() {
        return (AuthProvider provider, String token) -> {
            if (token != null && token.startsWith(DEV_PREFIX) && token.length() > DEV_PREFIX.length()) {
                return token;
            }
            throw new ApiException(ErrorCode.UNAUTHORIZED, "로그인하지 못했어요.");
        };
    }

    /** The Expo web dev server runs on another localhost port. */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/v1/**")
                .allowedOriginPatterns("http://localhost:*", "http://127.0.0.1:*")
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*");
    }
}
