package com.sharecamera.config;

import com.sharecamera.auth.AuthInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;

    public WebConfig(AuthInterceptor authInterceptor) {
        this.authInterceptor = authInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Public endpoints: login, refresh, and the invite preview (GET /v1/invites/{code}).
        // "/v1/invites/*" matches only the single-segment preview path, not ".../accept".
        // The RevenueCat webhook carries no bearer token; it checks its own shared secret header.
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/v1/**")
                .excludePathPatterns(
                        "/v1/auth/login", "/v1/auth/refresh", "/v1/invites/*", "/v1/webhooks/revenuecat");
    }
}
