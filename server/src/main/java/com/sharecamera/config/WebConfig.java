package com.sharecamera.config;

import com.sharecamera.auth.AuthInterceptor;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final List<String> allowedOrigins;

    public WebConfig(AuthInterceptor authInterceptor, AppProperties properties) {
        this.authInterceptor = authInterceptor;
        this.allowedOrigins = properties.cors().allowedOrigins();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Public endpoints: the ways into a session (guest join, Kakao login, password recovery and
        // the cookie calls), and the invite preview. "/v1/invites/*" matches only the single-segment
        // preview path, not ".../accept". The RevenueCat webhook checks its own shared secret.
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/v1/**")
                .excludePathPatterns(
                        "/v1/auth/kakao",
                        "/v1/auth/refresh",
                        "/v1/auth/logout",
                        "/v1/invites/*",
                        "/v1/invites/*/join",
                        "/v1/invites/*/members-with-pin",
                        "/v1/invites/*/recover",
                        "/v1/webhooks/revenuecat");
    }

    /**
     * The web page is served from the API's own domain and needs no CORS. Other origins get
     * access, cookie included, only when listed.
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (allowedOrigins == null || allowedOrigins.isEmpty()) {
            return;
        }
        registry.addMapping("/v1/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowCredentials(true)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*");
    }
}
