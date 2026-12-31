package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.auth.KakaoLoginClient;
import com.sharecamera.auth.ProviderAccountClient;
import com.sharecamera.common.ApiException;
import com.sharecamera.common.Db;
import com.sharecamera.common.ErrorCode;
import com.sharecamera.common.RateLimiter;
import com.sharecamera.payment.PaymentService;
import com.sharecamera.payment.PaymentService.Purchase;
import com.sharecamera.payment.PaymentService.VerifiedPayment;
import com.sharecamera.payment.Prices;
import com.sharecamera.plan.RoomPlanService;
import com.sharecamera.report.OperatorAlerts;
import com.sharecamera.report.OperatorNotifier;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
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
 * URLs behave as in production. Stubbed: Kakao's code exchange and unlink call and the
 * operator webhook. The clock that decides the rate limit windows
 * is fixed at noon in Seoul unless a test moves it; the limiter is emptied before each test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({IntegrationTest.FakeKakaoConfig.class, IntegrationTest.RecordingConfig.class})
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
        registry.add("app.auth.kakao.client-id", () -> "test-dummy-client-id");
        registry.add("app.invite.base-url", () -> "https://invite.test");
        registry.add("app.scheduling.enabled", () -> "false");
        registry.add("app.storage.endpoint", IntegrationTest::storageEndpoint);
        registry.add("app.storage.region", () -> "us-east-1");
        registry.add("app.storage.bucket", () -> BUCKET);
        registry.add("app.storage.access-key-id", () -> "test-dummy-user");
        registry.add("app.storage.secret-access-key", () -> "test-dummy-password");
    }

    /** Exchanges codes of the form "valid:{kakaoUserId}" and rejects everything else. */
    @TestConfiguration
    static class FakeKakaoConfig {
        @Bean
        @Primary
        KakaoLoginClient fakeKakaoLoginClient() {
            return (String code, String redirectUri) -> {
                if (code.startsWith("valid:")) {
                    return code.substring("valid:".length());
                }
                throw new ApiException(ErrorCode.UNAUTHORIZED, "invalid test code");
            };
        }
    }

    /**
     * The time the rate limiter sees. Noon in Seoul by default; a test that needs a later
     * window moves it and puts it back.
     */
    public static class TestClock extends Clock {

        public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

        private volatile Instant now = todayAt(12, 0);

        /** Today's date in Seoul at the given time of day. */
        public static Instant todayAt(int hour, int minute) {
            return LocalDate.now(SEOUL).atTime(LocalTime.of(hour, minute)).atZone(SEOUL).toInstant();
        }

        public void set(Instant instant) {
            now = instant;
        }

        public void reset() {
            now = todayAt(12, 0);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return SEOUL;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    /** Remembers every report notice instead of calling the operator webhook. */
    public static class RecordingOperatorNotifier implements OperatorNotifier {

        public final List<ReportNotice> notices = new CopyOnWriteArrayList<>();
        public volatile boolean fail;

        public final List<UnlinkNotice> unlinkNotices = new CopyOnWriteArrayList<>();

        @Override
        public void reportReceived(ReportNotice notice) {
            if (fail) {
                throw new IllegalStateException("operator webhook down (test)");
            }
            notices.add(notice);
        }

        @Override
        public void unlinkGaveUp(UnlinkNotice notice) {
            unlinkNotices.add(notice);
        }

        public final List<Alert> alerts = new CopyOnWriteArrayList<>();

        public record Alert(String kind, String message) {}

        @Override
        public void alert(String kind, String message) {
            alerts.add(new Alert(kind, message));
        }
    }

    /** Stands in for Kakao's unlink API. */
    public static class StubProviderAccountClient implements ProviderAccountClient {

        public volatile boolean kakaoEnabled = true;
        /** Makes unlink calls fail, as when Kakao is unreachable. */
        public volatile boolean failUnlink;
        public final List<String> kakaoUnlinked = new CopyOnWriteArrayList<>();

        @Override
        public boolean kakaoEnabled() {
            return kakaoEnabled;
        }

        @Override
        public void unlinkKakao(String kakaoUserId) {
            if (failUnlink) {
                throw new IllegalStateException("kakao down (test)");
            }
            kakaoUnlinked.add(kakaoUserId);
        }
    }

    @TestConfiguration
    static class RecordingConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        RecordingOperatorNotifier recordingOperatorNotifier() {
            return new RecordingOperatorNotifier();
        }

        @Bean
        @Primary
        StubProviderAccountClient stubProviderAccountClient() {
            return new StubProviderAccountClient();
        }
    }

    /** @param refreshToken the value of the refresh cookie */
    protected record Session(String accessToken, String refreshToken, String userId, boolean isNewUser) {}

    protected record Response(int status, JsonNode body) {}

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    protected RateLimiter rateLimiter;

    @Autowired
    protected TestClock clock;

    @Autowired
    protected RoomPlanService planService;

    @Autowired
    protected PaymentService paymentService;

    @Autowired
    protected Prices prices;

    @Autowired
    protected RecordingOperatorNotifier operatorNotices;

    @Autowired
    protected StubProviderAccountClient providerAccounts;

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static final String REFRESH_COOKIE = "refresh_token";
    static final String REDIRECT_URI = "https://web.test/kakao";

    @BeforeEach
    void emptyRateLimiter() {
        clock.reset();
        rateLimiter.reset();
        operatorAlerts.reset();
        operatorNotices.alerts.clear();
    }

    @Autowired
    protected OperatorAlerts operatorAlerts;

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

    /** The whole servlet response of a JSON request, to look at headers and cookies. */
    protected MockHttpServletResponse exchange(
            HttpMethod method, String path, Object body, Map<String, String> headers, String refreshCookie)
            throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.request(method, URI.create(path));
        headers.forEach(request::header);
        if (refreshCookie != null) {
            request.cookie(new Cookie(REFRESH_COOKIE, refreshCookie));
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    protected JsonNode json(MockHttpServletResponse response) throws Exception {
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        return content.isEmpty() ? null : objectMapper.readTree(content);
    }

    protected Response asResponse(MockHttpServletResponse response) throws Exception {
        return new Response(response.getStatus(), json(response));
    }

    protected MockHttpServletResponse refresh(String refreshCookie) throws Exception {
        return exchange(
                HttpMethod.POST, "/v1/auth/refresh", null, Map.of("X-Requested-With", "sharecamera"), refreshCookie);
    }

    /** A successful session answer as a Session: the body's token and user, the cookie's refresh token. */
    protected Session session(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode body = json(response);
        return new Session(
                body.get("accessToken").asText(),
                response.getCookie(REFRESH_COOKIE).getValue(),
                body.get("user").get("id").asText(),
                body.path("isNewUser").asBoolean());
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

    /** Logs in with Kakao through the real endpoint with the stubbed code exchange. */
    protected Session login(String kakaoUserId) throws Exception {
        return session(exchange(
                HttpMethod.POST,
                "/v1/auth/kakao",
                Map.of("code", "valid:" + kakaoUserId, "redirectUri", REDIRECT_URI),
                Map.of(),
                null));
    }

    /** A fresh Kakao user who has a nickname and has confirmed their age. */
    protected Session newUser(String nickname) throws Exception {
        Session session = login(uniqueProviderUserId());
        Response response = patch(
                "/v1/me",
                session.accessToken(),
                Map.of("nickname", nickname, "profileColor", "#FF8800", "ageConfirmed", true));
        assertThat(response.status()).isEqualTo(200);
        return session;
    }

    protected MockHttpServletResponse joinRequest(String code, String nickname) throws Exception {
        return exchange(
                HttpMethod.POST,
                "/v1/invites/" + code + "/join",
                Map.of("nickname", nickname, "profileColor", "#3366FF", "ageConfirmed", true),
                Map.of(),
                null);
    }

    /** A participant without login who joins the member's room. */
    protected Session newGuest(String nickname, String roomId, Session member) throws Exception {
        return session(joinRequest(createInvite(member, roomId), nickname));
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

    /**
     * A new gathering of a free room, to which the free limit applies (also the room's first),
     * whether or not one was already started today.
     */
    protected String startLimitedGathering(Session member, String roomId) throws Exception {
        aDayPasses(roomId);
        return startGathering(member, roomId);
    }

    /** What a gathering opened before the first one lost its exemption still carries. */
    protected void exemptFromLimit(String gatheringId) {
        jdbc.sql("UPDATE gatherings SET limit_exempt = true WHERE id = :id")
                .param("id", UUID.fromString(gatheringId))
                .update();
    }

    /**
     * A free room starts one gathering per Korean day: moves the starts of the room's
     * gatherings back a day, keeping their order, as if the next day had come.
     */
    protected void aDayPasses(String roomId) {
        jdbc.sql("UPDATE gatherings SET started_at = started_at - interval '1 day' WHERE room_id = :roomId")
                .param("roomId", UUID.fromString(roomId))
                .update();
    }

    protected static String newHash() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }

    protected static Map<String, Object> uploadRequest(String contentHash, String source) {
        return Map.of(
                "contentHash", contentHash,
                // The sizes of what putFiles sends: each address's own field name.
                "byteSize", "originalUrl".length(),
                "thumbByteSize", "thumbUrl".length(),
                "previewByteSize", "previewUrl".length(),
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

    // ---- plans

    /** The room's creator, who is the one that pays for it. */
    protected UUID creatorOf(String roomId) {
        return jdbc.sql("SELECT created_by FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query((rs, n) -> rs.getObject(1, UUID.class))
                .single();
    }

    /** Today in Korea, moved by the given number of days. */
    protected static LocalDate seoulDay(int daysFromToday) {
        return LocalDate.now(TestClock.SEOUL).plusDays(daysFromToday);
    }

    /** What a confirmed first subscription payment does. Returns the payment's id. */
    protected UUID subscribe(String roomId) {
        Instant now = Db.now();
        return paymentService.apply(
                new VerifiedPayment(
                        Purchase.SUBSCRIPTION_START,
                        creatorOf(roomId),
                        UUID.fromString(roomId),
                        null,
                        null,
                        now.plusSeconds(30 * 86400),
                        prices.subscriptionMonthly(),
                        "test-" + UUID.randomUUID(),
                        now),
                now);
    }

    /** What a confirmed prepaid payment does. Returns the payment's id. */
    protected UUID prepay(String roomId, String tier, LocalDate eventDate) {
        Instant now = Db.now();
        return paymentService.apply(
                new VerifiedPayment(
                        Purchase.PREPAID,
                        creatorOf(roomId),
                        UUID.fromString(roomId),
                        tier,
                        eventDate,
                        null,
                        prices.prepaid(tier),
                        "test-" + UUID.randomUUID(),
                        now),
                now);
    }

    /** The event gathering of a prepaid room. */
    protected String eventGathering(String roomId) {
        return jdbc.sql("SELECT id::text FROM gatherings WHERE room_id = :roomId AND is_event")
                .param("roomId", UUID.fromString(roomId))
                .query(String.class)
                .single();
    }

    /** Moves the end of the room's paid period into the past. The interval is a test constant. */
    protected void setPeriodEndAgo(String roomId, String ago) {
        jdbc.sql("UPDATE subscriptions SET current_period_end = now() - interval '" + ago
                        + "' WHERE room_id = :roomId AND status = 'active'")
                .param("roomId", UUID.fromString(roomId))
                .update();
    }

    /** The paid period is over and the hourly job has run. */
    protected void expireSubscription(String roomId) {
        setPeriodEndAgo(roomId, "2 hours");
        planService.expireEndedSubscriptions(Instant.now());
    }

    protected String roomPlan(String roomId) {
        return jdbc.sql("SELECT plan FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query(String.class)
                .single();
    }

    /** Status of the room's subscription in force, or of its latest one; null when it never had one. */
    protected String subscriptionStatus(String roomId) {
        return jdbc.sql("""
                        SELECT status FROM subscriptions WHERE room_id = :roomId
                         ORDER BY CASE status WHEN 'active' THEN 0 ELSE 1 END, current_period_end DESC
                         LIMIT 1
                        """)
                .param("roomId", UUID.fromString(roomId))
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** A membership put in directly, for a participant who could not join by invite. */
    protected void seedMember(String roomId, Session user) {
        jdbc.sql("INSERT INTO room_members (room_id, user_id, joined_at) VALUES (:roomId, :userId, now())")
                .param("roomId", UUID.fromString(roomId))
                .param("userId", UUID.fromString(user.userId()))
                .update();
    }

    /** Adds members straight into the table, to reach a member count without hundreds of joins. */
    protected void seedMembers(String roomId, int count) {
        for (int i = 0; i < count; i++) {
            UUID userId = UUID.randomUUID();
            jdbc.sql("INSERT INTO users (id, nickname, status, created_at) VALUES (:id, 'seed', 'active', now())")
                    .param("id", userId)
                    .update();
            jdbc.sql("INSERT INTO room_members (room_id, user_id, joined_at) VALUES (:roomId, :userId, now())")
                    .param("roomId", UUID.fromString(roomId))
                    .param("userId", userId)
                    .update();
        }
    }

    /** rooms.coverage_ended_at; null unless the room's subscription ended. */
    protected Instant coverageEndedAt(String roomId) {
        return jdbc.sql("SELECT coverage_ended_at FROM rooms WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .query((rs, n) -> java.util.Optional.ofNullable(rs.getObject(1, java.time.OffsetDateTime.class)))
                .single()
                .map(java.time.OffsetDateTime::toInstant)
                .orElse(null);
    }

    /** Moves the time the room's subscription ended into the past. The interval is a test constant. */
    protected void setCoverageEndedAgo(String roomId, String ago) {
        jdbc.sql("UPDATE rooms SET coverage_ended_at = now() - interval '" + ago + "' WHERE id = :id")
                .param("id", UUID.fromString(roomId))
                .update();
    }
}
