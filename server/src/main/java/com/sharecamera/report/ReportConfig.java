package com.sharecamera.report;

import com.sharecamera.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ReportConfig {

    private static final Logger log = LoggerFactory.getLogger(ReportConfig.class);

    /** The operator webhook when configured; otherwise notices are dropped (the rows stay in the database). */
    @Bean
    OperatorNotifier operatorNotifier(AppProperties properties) {
        String url = properties.report().operatorWebhookUrl();
        if (url == null || url.isBlank()) {
            log.warn("OPERATOR_WEBHOOK_URL is not set: reports are stored but the operator is not notified");
            return new OperatorNotifier() {
                @Override
                public void reportReceived(ReportNotice notice) {}

                @Override
                public void unlinkGaveUp(UnlinkNotice notice) {}
            };
        }
        return new WebhookOperatorNotifier(url);
    }
}
