package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sharecamera.common.ApiExceptionHandler;
import com.sharecamera.config.AppProperties;
import com.sharecamera.report.OperatorAlerts;
import com.sharecamera.storage.PhotoStorage;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkException;

/** A storage that answers late: ordinary calls give up, a copy is given its longer time. */
class StorageTimeoutTest {

    private static final Duration ANSWERS_AFTER = Duration.ofSeconds(2);

    @Test
    void onlyTheLongCallsWaitPastTheOrdinaryTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            try {
                Thread.sleep(ANSWERS_AFTER);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "<CopyObjectResult><ETag>\"e\"</ETag></CopyObjectResult>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        PhotoStorage storage = storage("http://127.0.0.1:" + server.getAddress().getPort());
        try {
            storage.copy("from", "to");

            assertThatThrownBy(() -> storage.delete("key"))
                    .isInstanceOf(SdkException.class)
                    .satisfies(e -> assertThat(new ApiExceptionHandler(mock(OperatorAlerts.class))
                                    .handleOther((Exception) e)
                                    .getStatusCode()
                                    .value())
                            .isEqualTo(503));
        } finally {
            server.stop(0);
        }
    }

    private static PhotoStorage storage(String endpoint) {
        AppProperties properties = mock(AppProperties.class, RETURNS_DEEP_STUBS);
        AppProperties.Storage config = new AppProperties.Storage(
                endpoint, "", "auto", "bucket", "dummy-id", "dummy-key",
                Duration.ofHours(1), Duration.ofMinutes(15), Duration.ofMinutes(5), Duration.ofHours(1),
                1, 1, 1,
                Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(10));
        when(properties.storage()).thenReturn(config);
        return new PhotoStorage(properties);
    }
}
