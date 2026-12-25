package com.sharecamera.report;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Posts {"text": "..."} to the operator's webhook URL (the format chat tools' incoming
 * webhooks accept). Only ids and the reason are sent; no nickname, no file address.
 */
public class WebhookOperatorNotifier implements OperatorNotifier {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final String webhookUrl;
    private final RestClient restClient;

    public WebhookOperatorNotifier(String webhookUrl) {
        this.webhookUrl = webhookUrl;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build());
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public void reportReceived(ReportNotice notice) {
        String text = "[신고] report=" + notice.reportId()
                + " photo=" + notice.photoId()
                + " reporter=" + notice.reporterId()
                + " target=" + notice.targetUserId()
                + "\n사유: " + notice.reason();
        restClient.post()
                .uri(webhookUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("text", text))
                .retrieve()
                .toBodilessEntity();
    }
}
