package com.sharecamera.health;

import com.sharecamera.config.AppProperties;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the container's health check and an outside uptime monitor: up when the database answers
 * in time. Public, outside /v1: no login, no rate limit, no request log. Calls that arrive
 * together share one query, so asking often cannot drain the connection pool.
 */
@RestController
public class HealthController {

    private final JdbcClient jdbc;
    private final Duration timeout;
    private FutureTask<Integer> running;

    public HealthController(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.timeout = properties.health().timeout();
    }

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        boolean up = databaseAnswers();
        return ResponseEntity.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .body(Map.of("status", up ? "ok" : "down"));
    }

    private boolean databaseAnswers() {
        try {
            query().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (ExecutionException | TimeoutException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private synchronized FutureTask<Integer> query() {
        if (running == null || running.isDone()) {
            running = new FutureTask<>(() -> jdbc.sql("SELECT 1").query(Integer.class).single());
            Thread.ofVirtual().start(running);
        }
        return running;
    }
}
