package com.sharecamera.push;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.google.firebase.messaging.SendResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Firebase Cloud Messaging through the Firebase Admin SDK. */
public class FcmPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(FcmPushSender.class);
    // FCM accepts at most 500 tokens per multicast call.
    private static final int MAX_TOKENS_PER_CALL = 500;

    private final FirebaseMessaging messaging;

    public FcmPushSender(String serviceAccountJson) {
        try {
            FirebaseOptions options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(
                            new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8))))
                    .build();
            this.messaging = FirebaseMessaging.getInstance(FirebaseApp.initializeApp(options, "sharecamera"));
        } catch (IOException | RuntimeException e) {
            // The exception message could echo parts of the credentials; keep only its type.
            throw new IllegalStateException(
                    "FCM_CREDENTIALS_JSON is not a usable service account: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public List<String> send(List<String> pushTokens, PushMessage message) {
        List<String> unregistered = new ArrayList<>();
        for (int from = 0; from < pushTokens.size(); from += MAX_TOKENS_PER_CALL) {
            List<String> chunk = pushTokens.subList(from, Math.min(from + MAX_TOKENS_PER_CALL, pushTokens.size()));
            MulticastMessage multicast = MulticastMessage.builder()
                    .addAllTokens(chunk)
                    .setNotification(Notification.builder()
                            .setTitle(message.title())
                            .setBody(message.body())
                            .build())
                    .putAllData(message.data())
                    .build();
            try {
                BatchResponse response = messaging.sendEachForMulticast(multicast);
                List<SendResponse> responses = response.getResponses();
                for (int i = 0; i < responses.size(); i++) {
                    FirebaseMessagingException error = responses.get(i).getException();
                    if (error != null && error.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) {
                        unregistered.add(chunk.get(i));
                    }
                }
                if (response.getFailureCount() > 0) {
                    log.warn("FCM: {} of {} notification(s) failed", response.getFailureCount(), chunk.size());
                }
            } catch (FirebaseMessagingException e) {
                log.warn("FCM send failed: {}", e.getMessagingErrorCode());
            }
        }
        return unregistered;
    }
}
