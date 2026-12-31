package com.sharecamera.report;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Posts {"text": "..."} to the operator's webhook URL (the format chat tools' incoming
 * webhooks accept). Only internal ids and the reason are sent; no nickname, no file address,
 * no login identifier.
 */
public class WebhookOperatorNotifier implements OperatorNotifier {

    private static final Logger log = LoggerFactory.getLogger(WebhookOperatorNotifier.class);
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
                + "\n사유: " + escape(notice.reason());
        post(text);
    }

    @Override
    public void unlinkGaveUp(UnlinkNotice notice) {
        post("[연결 끊기 실패] unlink=" + notice.unlinkId()
                + " user=" + notice.userId()
                + " provider=" + notice.provider()
                + " attempts=" + notice.attempts()
                + "\n탈퇴한 사용자의 로그인 제공자 연결을 끊지 못했어요. 제공자 콘솔에서 확인이 필요해요.");
    }

    @Override
    public void alert(String kind, String message) {
        try {
            post("[알림] " + escape(kind) + "\n" + escape(message));
        } catch (RuntimeException e) {
            // Type only: the exception's message holds the webhook URL.
            log.error("Operator alert '{}' could not be sent: {}", kind, e.getClass().getSimpleName());
        }
    }

    /** Chat tools read {@code <...>} as mentions and links. */
    private static String escape(String typed) {
        return typed.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private void post(String text) {
        restClient.post()
                .uri(webhookUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("text", text))
                .retrieve()
                .toBodilessEntity();
    }
}
