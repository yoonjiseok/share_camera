package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.auth.AuthProvider;
import com.sharecamera.auth.SocialTokenVerifier;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.push.PushMessage;
import com.sharecamera.push.PushSender;
import com.sharecamera.report.OperatorNotifier;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Full application against a real PostgreSQL and a real S3-compatible storage (MinIO), both
 * in Testcontainers, so partial unique indexes, CHECK constraints, row locks and presigned
 * URLs behave as in production. Stubbed: the login provider's token check, the push
 * provider and the operator webhook.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({IntegrationTest.FakeVerifierConfig.class, IntegrationTest.RecordingConfig.class})
public abstract class IntegrationTest {

    /** Containers shared by all test classes; stopped by Testcontainers when the JVM exits. */
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    // The official minio/minio image is no longer published; this is Chainguard's build of MinIO.
    // The data directory is a tmpfs because the image runs as a non-root user.
    static final GenericContainer<?> MINIO = new GenericContainer<>("cgr.dev/chainguard/minio:latest")
            .withEnv("MINIO_ROOT_USER", "test-dummy-user")
            .withEnv("MINIO_ROOT_PASSWORD", "test-dummy-password")
            .withTmpFs(Map.of("/data", "rw"))
            .withCommand("server", "/data")
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    static final String BUCKET = "sharecamera-test";
    static final String WEBHOOK_AUTH = "test-dummy-webhook-auth";

    /** Direct storage access for assertions and for creating the bucket. */
    static final S3Client S3;

    static {
        POSTGRES.start();
        MINIO.start();
        S3 = S3Client.builder()
                .endpointOverride(URI.create(storageEndpoint()))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test-dummy-user", "test-dummy-password")))
                .serviceConfiguration(
                        S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
        S3.createBucket(b -> b.bucket(BUCKET));
    }

    static String storageEndpoint() {
        return "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registerProperties(registry);
    }

    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // Dummy values for tests only.
        registry.add("app.auth.jwt-secret", () -> "test-only-dummy-secret-test-only-dummy-secret");
        registry.add("app.auth.kakao.app-id", () -> "0");
        registry.add("app.auth.apple.client-id", () -> "com.sharecamera.app.test");
        registry.add("app.invite.base-url", () -> "https://invite.test");
        registry.add("app.scheduling.enabled", () -> "false");
        registry.add("app.storage.endpoint", IntegrationTest::storageEndpoint);
        registry.add("app.storage.region", () -> "us-east-1");
        registry.add("app.storage.bucket", () -> BUCKET);
        registry.add("app.storage.access-key-id", () -> "test-dummy-user");
        registry.add("app.storage.secret-access-key", () -> "test-dummy-password");
        registry.add("app.subscription.revenuecat-webhook-auth", () -> WEBHOOK_AUTH);
    }

    /** Accepts tokens of the form "valid:{providerUserId}" and rejects everything else. */
    @TestConfiguration
    static class FakeVerifierConfig {
        @Bean
        @Primary
        SocialTokenVerifier fakeSocialTokenVerifier() {
            return (AuthProvider provider, String token) -> {
                if (token.startsWith("valid:")) {
                    return token.substring("valid:".length());
                }
                throw new ApiException(ErrorCode.UNAUTHORIZED, "invalid test token");
            };
        }
    }

    /** Remembers every push instead of calling FCM. */
    public static class RecordingPushSender implements PushSender {

        public record Sent(List<String> pushTokens, PushMessage message) {}

        private final List<Sent> sent = new CopyOnWriteArrayList<>();
        /** Tokens to report as unregistered on the next send that includes them. */
        public final Set<String> unregistered = ConcurrentHashMap.newKeySet();

        @Override
        public List<String> send(List<String> pushTokens, PushMessage message) {
            sent.add(new Sent(List.copyOf(pushTokens), message));
            return pushTokens.stream().filter(unregistered::contains).toList();
        }

        /** Messages delivered to this token, oldest first. */
        public List<PushMessage> to(String pushToken) {
            return sent.stream()
                    .filter(s -> s.pushTokens().contains(pushToken))
                    .map(Sent::message)
                    .toList();
        }

        public List<String> kindsTo(String pushToken) {
            return to(pushToken).stream().map(m -> m.data().get("kind")).toList();
        }
    }

    /** Remembers every report notice instead of calling the operator webhook. */
    public static class RecordingOperatorNotifier implements OperatorNotifier {

        public final List<ReportNotice> notices = new CopyOnWriteArrayList<>();
        public volatile boolean fail;

        @Override
        public void reportReceived(ReportNotice notice) {
            if (fail) {
                throw new IllegalStateException("operator webhook down (test)");
            }
            notices.add(notice);
        }
    }

    @TestConfiguration
    static class RecordingConfig {
        @Bean
        @Primary
        RecordingPushSender recordingPushSender() {
            return new RecordingPushSender();
        }

        @Bean
        @Primary
        RecordingOperatorNotifier recordingOperatorNotifier() {
            return new RecordingOperatorNotifier();
        }
    }

    protected record Session(String accessToken, String refreshToken, String userId, boolean isNewUser) {}

    protected record Response(int status, JsonNode body) {}

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected RecordingPushSender pushes;

    @Autowired
    protected RecordingOperatorNotifier operatorNotices;

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    protected Response call(HttpMethod method, String path, String accessToken, Object body) throws Exception {
        return callWithAuthorization(method, path, accessToken == null ? null : "Bearer " + accessToken, body);
    }

    protected Response callWithAuthorization(HttpMethod method, String path, String authorization, Object body)
            throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, URI.create(path));
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        return new Response(response.getStatus(), content.isEmpty() ? null : objectMapper.readTree(content));
    }

    protected Response get(String path, String accessToken) throws Exception {
        return call(HttpMethod.GET, path, accessToken, null);
    }

    protected Response post(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.POST, path, accessToken, body);
    }

    protected Response patch(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.PATCH, path, accessToken, body);
    }

    protected Response put(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.PUT, path, accessToken, body);
    }

    protected Response delete(String path, String accessToken, Object body) throws Exception {
        return call(HttpMethod.DELETE, path, accessToken, body);
    }

    protected static void assertError(Response response, int status, String code) {
        assertThat(response.status()).isEqualTo(status);
        assertThat(response.body().get("code").asText()).isEqualTo(code);
        assertThat(response.body().get("message").asText()).isNotBlank();
    }

    protected static String uniqueProviderUserId() {
        return "test-" + UUID.randomUUID();
    }

    /** Logs in through the real endpoint with the stubbed provider check. */
    protected Session login(String provider, String providerUserId) throws Exception {
        Response response =
                post("/v1/auth/login", null, Map.of("provider", provider, "token", "valid:" + providerUserId));
        assertThat(response.status()).isEqualTo(200);
        JsonNode body = response.body();
        return new Session(
                body.get("accessToken").asText(),
                body.get("refreshToken").asText(),
                body.get("user").get("id").asText(),
                body.get("isNewUser").asBoolean());
    }

    /** A fresh user who has a nickname and has confirmed their age. */
    protected Session newUser(String nickname) throws Exception {
        Session session = login("kakao", uniqueProviderUserId());
        Response response = patch(
                "/v1/me",
                session.accessToken(),
                Map.of("nickname", nickname, "profileColor", "#FF8800", "ageConfirmed", true));
        assertThat(response.status()).isEqualTo(200);
        return session;
    }

    protected String createRoom(Session owner, String name) throws Exception {
        Response response = post("/v1/rooms", owner.accessToken(), Map.of("name", name));
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("id").asText();
    }

    protected String createInvite(Session member, String roomId) throws Exception {
        Response response = post("/v1/rooms/" + roomId + "/invites", member.accessToken(), null);
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("code").asText();
    }

    protected void join(Session user, String roomId, Session existingMember) throws Exception {
        String code = createInvite(existingMember, roomId);
        assertThat(post("/v1/invites/" + code + "/accept", user.accessToken(), null).status())
                .isEqualTo(200);
    }

    // ---- gatherings and photos

    protected String startGathering(Session member, String roomId) throws Exception {
        Response response = post("/v1/rooms/" + roomId + "/gatherings", member.accessToken(), Map.of());
        assertThat(response.status()).isEqualTo(200);
        return response.body().get("id").asText();
    }

    protected void endGathering(Session member, String gatheringId) throws Exception {
        assertThat(post("/v1/gatherings/" + gatheringId + "/end", member.accessToken(), null).status())
                .isEqualTo(200);
    }

    /** The room's first gathering has no limit; this opens a second one, to which the free limit applies. */
    protected String startLimitedGathering(Session member, String roomId) throws Exception {
        endGathering(member, startGathering(member, roomId));
        return startGathering(member, roomId);
    }

    protected static String newHash() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }

    protected static Map<String, Object> uploadRequest(String contentHash, String source) {
        return Map.of(
                "contentHash", contentHash,
                "byteSize", 3,
                "width", 4032,
                "height", 3024,
                "mimeType", "image/jpeg",
                "takenAt", "2026-12-24T10:15:30Z",
                "source", source);
    }

    protected Response startUpload(Session uploader, String gatheringId, String contentHash, String source)
            throws Exception {
        return post("/v1/gatherings/" + gatheringId + "/photos", uploader.accessToken(), uploadRequest(contentHash, source));
    }

    /** PUTs a few bytes to each of the three presigned upload addresses, as the app would. */
    protected static void putFiles(JsonNode uploads) throws Exception {
        for (String field : List.of("originalUrl", "thumbUrl", "previewUrl")) {
            assertThat(httpPut(uploads.get(field).asText(), field.getBytes(StandardCharsets.UTF_8)))
                    .isEqualTo(200);
        }
    }

    protected static int httpPut(String url, byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "image/jpeg")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    protected static HttpResponse<String> httpGet(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Start + upload the files, without completing. Returns the pending photo's id. */
    protected String uploadFilesOnly(Session uploader, String gatheringId) throws Exception {
        Response started = startUpload(uploader, gatheringId, newHash(), "camera");
        assertThat(started.status()).isEqualTo(200);
        putFiles(started.body().get("uploads"));
        return started.body().get("photo").get("id").asText();
    }

    /** The whole upload flow through the API and the storage. Returns the completed Photo. */
    protected JsonNode uploadPhoto(Session uploader, String gatheringId) throws Exception {
        String photoId = uploadFilesOnly(uploader, gatheringId);
        Response completed = post("/v1/photos/" + photoId + "/complete", uploader.accessToken(), null);
        assertThat(completed.status()).isEqualTo(200);
        return completed.body();
    }

    /**
     * Inserts ready, unlocked photos straight into the table (no files), to reach a count
     * without hundreds of uploads. They are older than anything uploaded afterwards.
     */
    protected void seedReadyPhotos(String gatheringId, Session uploader, int count) {
        jdbc.sql("""
                        INSERT INTO photos (id, gathering_id, room_id, uploader_id, status, source,
                                            original_key, thumb_key, preview_key, content_hash,
                                            byte_size, width, height, mime_type, taken_at, created_at, uploaded_at)
                        SELECT gen_random_uuid(), g.id, g.room_id, :uploaderId, 'ready', 'camera',
                               'seed/' || gen_random_uuid() || '/original',
                               'seed/' || gen_random_uuid() || '/thumb',
                               'seed/' || gen_random_uuid() || '/preview',
                               'seed-' || gen_random_uuid(),
                               1000, 100, 100, 'image/jpeg', now(), now(),
                               now() - interval '1 hour' + i * interval '1 second'
                          FROM gatherings g, generate_series(1, :count) AS i
                         WHERE g.id = :gatheringId
                        """)
                .param("uploaderId", UUID.fromString(uploader.userId()))
                .param("count", count)
                .param("gatheringId", UUID.fromString(gatheringId))
                .update();
        jdbc.sql("""
                        UPDATE gatherings
                           SET photo_count = (SELECT count(*) FROM photos p
                                               WHERE p.gathering_id = gatherings.id AND p.status = 'ready')
                         WHERE id = :gatheringId
                        """)
                .param("gatheringId", UUID.fromString(gatheringId))
                .update();
    }

    protected Map<String, Object> photoRow(String photoId) {
        return jdbc.sql("SELECT * FROM photos WHERE id = :id")
                .param("id", UUID.fromString(photoId))
                .query()
                .singleRow();
    }

    protected String photoStatus(String photoId) {
        return (String) photoRow(photoId).get("status");
    }

    protected boolean photoLocked(String photoId) {
        return (Boolean) photoRow(photoId).get("locked");
    }

    protected static boolean objectExists(String key) {
        try {
            S3.headObject(b -> b.bucket(BUCKET).key(key));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    protected int queuedDeletions(String photoId) {
        Map<String, Object> row = photoRow(photoId);
        return jdbc.sql("SELECT count(*) FROM storage_deletions WHERE object_key IN (:keys)")
                .param("keys", List.of(row.get("original_key"), row.get("thumb_key"), row.get("preview_key")))
                .query(Integer.class)
                .single();
    }

    // ---- devices and subscriptions

    /** Registers a device and returns its (dummy) push token. */
    protected String registerDevice(Session user) throws Exception {
        String pushToken = "dummy-push-" + UUID.randomUUID();
        assertThat(post("/v1/devices", user.accessToken(), Map.of("platform", "ios", "pushToken", pushToken))
                        .status())
                .isEqualTo(204);
        return pushToken;
    }

    /** A RevenueCat webhook body in the documented shape, with only the fields a test needs. */
    protected static Map<String, Object> revenueCatEvent(
            String type, String eventId, String appUserId, String roomId, String storeRef, Instant expiresAt) {
        Map<String, Object> event = new HashMap<>();
        event.put("id", eventId);
        event.put("type", type);
        event.put("app_user_id", appUserId);
        event.put("original_app_user_id", appUserId);
        event.put("product_id", "room_monthly");
        event.put("period_type", "NORMAL");
        event.put("store", "APP_STORE");
        event.put("environment", "SANDBOX");
        event.put("original_transaction_id", storeRef);
        event.put("transaction_id", storeRef + "-" + eventId);
        event.put("event_timestamp_ms", Instant.now().toEpochMilli());
        event.put("purchased_at_ms", Instant.now().toEpochMilli());
        event.put("expiration_at_ms", expiresAt == null ? null : expiresAt.toEpochMilli());
        if (roomId != null) {
            event.put(
                    "subscriber_attributes",
                    Map.of("roomId", Map.of("value", roomId, "updated_at_ms", Instant.now().toEpochMilli())));
        }
        Map<String, Object> body = new HashMap<>();
        body.put("api_version", "1.0");
        body.put("event", event);
        return body;
    }

    protected Response webhook(Map<String, Object> body) throws Exception {
        return callWithAuthorization(HttpMethod.POST, "/v1/webhooks/revenuecat", WEBHOOK_AUTH, body);
    }

    /** Subscribes the room through the webhook, paid by {@code payer}. Returns the store reference used. */
    protected String subscribe(Session payer, String roomId) throws Exception {
        String storeRef = "txn-" + UUID.randomUUID();
        Response response = webhook(revenueCatEvent(
                "INITIAL_PURCHASE",
                "evt-" + UUID.randomUUID(),
                payer.userId(),
                roomId,
                storeRef,
                Instant.now().plus(Duration.ofDays(30))));
        assertThat(response.status()).isEqualTo(200);
        assertThat(subscriptionStatus(roomId)).isEqualTo("active");
        return storeRef;
    }

    /** Moves the end of the subscription's paid period into the past. The interval is a test constant. */
    protected void setPeriodEndAgo(String storeRef, String ago) {
        jdbc.sql("UPDATE subscriptions SET current_period_end = now() - interval '" + ago + "' WHERE store_ref = :ref")
                .param("ref", storeRef)
                .update();
    }

    /** Status of the room's subscription row in force, or of its latest row; null when there is none. */
    protected String subscriptionStatus(String roomId) {
        return jdbc.sql("""
                        SELECT status FROM subscriptions WHERE room_id = :roomId
                         ORDER BY CASE status WHEN 'active' THEN 0 WHEN 'grace' THEN 1 ELSE 2 END, updated_at DESC
                         LIMIT 1
                        """)
                .param("roomId", UUID.fromString(roomId))
                .query(String.class)
                .optional()
                .orElse(null);
    }
}
