package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sharecamera.config.AppProperties;
import com.sharecamera.health.HealthController;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A database that fails or does not answer in time makes the health check say "down". */
class HealthDownTest {

    @Test
    void aFailingDatabaseIsDown() {
        JdbcClient jdbc = mock(JdbcClient.class);
        when(jdbc.sql("SELECT 1")).thenThrow(new IllegalStateException("no database"));

        assertDown(jdbc);
    }

    @Test
    void aSilentDatabaseIsDownAfterTheTimeout() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        when(jdbc.sql("SELECT 1").query(Integer.class).single()).thenAnswer(call -> {
            Thread.sleep(2_000);
            return 1;
        });

        long started = System.nanoTime();
        assertDown(jdbc);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
    }

    private static void assertDown(JdbcClient jdbc) {
        AppProperties properties = mock(AppProperties.class, RETURNS_DEEP_STUBS);
        AppProperties.Health health = new AppProperties.Health(Duration.ofMillis(100));
        when(properties.health()).thenReturn(health);
        var response = new HealthController(jdbc, properties).health();
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody()).isEqualTo(Map.of("status", "down"));
    }
}
