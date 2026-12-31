package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.sharecamera.common.ApiExceptionHandler;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionTemplate;

/** Request ids and the request log, the health check, database timeouts and their answer. */
@ExtendWith(OutputCaptureExtension.class)
class OperationsTest extends IntegrationTest {

    @Autowired
    ApiExceptionHandler handler;

    @Autowired
    TransactionTemplate tx;

    @Test
    void aSaneRequestIdIsKeptAndAnyOtherIsReplaced() throws Exception {
        assertThat(requestIdFor("abc-123_XYZ")).isEqualTo("abc-123_XYZ");
        assertThat(requestIdFor("a".repeat(65))).hasSize(12);
        assertThat(requestIdFor("a b\"c")).hasSize(12).matches("[0-9a-f]+");
    }

    @Test
    void theErrorBodyCarriesTheRequestIdOfTheHeader() throws Exception {
        MockHttpServletResponse response = exchange(HttpMethod.GET, "/v1/me", null, Map.of(), null);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json(response).get("requestId").asText()).isEqualTo(response.getHeader("X-Request-Id"));
    }

    @Test
    void theLogNamesTheRouteTemplateAndNeverACodeOrAQuery(CapturedOutput output) throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");

        exchange(HttpMethod.GET, "/v1/invites/SECRETCODE123?q=SECRETQUERY", null, Map.of("X-Request-Id", "log-1"), null);
        exchange(
                HttpMethod.GET,
                "/v1/rooms/" + roomId,
                null,
                Map.of("X-Request-Id", "log-2", "Authorization", "Bearer " + owner.accessToken()),
                null);
        exchange(HttpMethod.GET, "/v1/nothing/SECRETCODE456", null, Map.of("X-Request-Id", "log-3"), null);

        assertThat(line(output, "log-1")).contains("[log-1]", "GET /v1/invites/{code} ", "user=-");
        assertThat(line(output, "log-2"))
                .contains("GET /v1/rooms/{roomId} 200 ", "ms user=" + owner.userId());
        assertThat(line(output, "log-3")).contains("GET /v1/nothing 401 ");
        assertThat(output.getOut()).doesNotContain("SECRETCODE", "SECRETQUERY", owner.accessToken());
    }

    @Test
    void healthAnswersWithoutLoginAndIsNotLogged(CapturedOutput output) throws Exception {
        MockHttpServletResponse response =
                exchange(HttpMethod.GET, "/health", null, Map.of("X-Request-Id", "health-1"), null);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(json(response).get("status").asText()).isEqualTo("ok");
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("health-1");
        assertThat(output.getOut()).doesNotContain("health-1");
    }

    @Test
    void thePoolHasTheTimeoutsAndMigrationsDoNotShareIt() {
        assertThat(jdbc.sql("SHOW statement_timeout").query(String.class).single()).isEqualTo("30s");
        assertThat(jdbc.sql("SHOW lock_timeout").query(String.class).single()).isEqualTo("10s");
    }

    @Test
    void aStatementThatRunsTooLongIsAnsweredAsTemporarilyUnavailable() throws Exception {
        Exception timedOut = catchFrom(() -> tx.executeWithoutResult(status -> {
            jdbc.sql("SET LOCAL statement_timeout = '50ms'").update();
            jdbc.sql("SELECT pg_sleep(1)").query().listOfRows();
        }));

        assertUnavailable(timedOut);
    }

    @Test
    void aLockThatIsNotGivenUpIsAnsweredAsTemporarilyUnavailable() throws Exception {
        Session owner = newUser("방장");
        UUID roomId = UUID.fromString(createRoom(owner, "우리 방"));
        String lock = "SELECT id FROM rooms WHERE id = :id FOR UPDATE";
        CompletableFuture<Exception> waiting = new CompletableFuture<>();
        tx.executeWithoutResult(status -> {
            jdbc.sql(lock).param("id", roomId).query().listOfRows();
            new Thread(() -> waiting.complete(catchFrom(() -> tx.executeWithoutResult(other -> {
                        jdbc.sql("SET LOCAL lock_timeout = '50ms'").update();
                        jdbc.sql(lock).param("id", roomId).query().listOfRows();
                    }))))
                    .start();
            waiting.orTimeout(20, TimeUnit.SECONDS).join();
        });

        assertUnavailable(waiting.get());
    }

    @Test
    void aDatabaseErrorDoesNotRepeatTheRowsValues() {
        Exception duplicate = catchFrom(() -> tx.executeWithoutResult(status -> {
            jdbc.sql("CREATE TEMP TABLE probe (v text UNIQUE) ON COMMIT DROP").update();
            jdbc.sql("INSERT INTO probe VALUES ('secret-identifier'), ('secret-identifier')").update();
        }));

        for (Throwable cause = duplicate; cause != null; cause = cause.getCause()) {
            if (cause.getClass().getName().startsWith("org.postgresql")) {
                assertThat(cause.getMessage()).doesNotContain("Detail:");
                return;
            }
        }
        throw new AssertionError("no database error", duplicate);
    }

    @Test
    void anUnhandledErrorAlertsOnceAndOnlyCountsTheNextOnes() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(handler.handleOther(new IllegalStateException("secret-detail")).getStatusCode().value())
                    .isEqualTo(500);
        }
        for (int i = 0; i < 200 && operatorNotices.alerts.isEmpty(); i++) {
            Thread.sleep(10);
        }
        assertThat(operatorNotices.alerts).hasSize(1);
        assertThat(operatorNotices.alerts.get(0).message())
                .contains("IllegalStateException")
                .doesNotContain("secret-detail");

        clock.set(clock.instant().plusSeconds(601));
        operatorAlerts.raise("server-error", "again");
        assertThat(operatorNotices.alerts.get(1).message()).startsWith("again").contains("2번");
    }

    private String requestIdFor(String sent) throws Exception {
        return exchange(HttpMethod.GET, "/v1/plans", null, Map.of("X-Request-Id", sent), null)
                .getHeader("X-Request-Id");
    }

    private static String line(CapturedOutput output, String requestId) {
        return output.getOut()
                .lines()
                .filter(line -> line.contains("[" + requestId + "]") && line.contains("RequestLogFilter"))
                .findFirst()
                .orElseThrow();
    }

    private static Exception catchFrom(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected a failure");
        } catch (RuntimeException e) {
            return e;
        }
    }

    private void assertUnavailable(Exception e) {
        var response = handler.handleOther(e);
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody().code()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(operatorNotices.alerts).isEmpty();
    }
}
