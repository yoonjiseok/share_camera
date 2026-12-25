package com.sharecamera.push;

import com.sharecamera.config.AppProperties;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class PushConfig {

    private static final Logger log = LoggerFactory.getLogger(PushConfig.class);

    /** FCM when credentials are configured; otherwise notifications are silently dropped. */
    @Bean
    PushSender pushSender(AppProperties properties) {
        String credentials = properties.push().fcmCredentialsJson();
        if (credentials == null || credentials.isBlank()) {
            log.info("FCM is not configured: push notifications are not sent");
            return (pushTokens, message) -> List.of();
        }
        return new FcmPushSender(credentials);
    }
}
