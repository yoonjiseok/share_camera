package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharecamera.report.OperatorNotifier.ReportNotice;
import com.sharecamera.report.WebhookOperatorNotifier;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class WebhookTextTest {

    @Test
    void whatAReporterTypesCannotBecomeMarkupInTheOperatorsChat() throws Exception {
        AtomicReference<byte[]> received = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            received.set(exchange.getRequestBody().readAllBytes());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            new WebhookOperatorNotifier("http://127.0.0.1:" + server.getAddress().getPort() + "/hook")
                    .reportReceived(new ReportNotice(
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            "<!channel> a & <https://x|y>"));
        } finally {
            server.stop(0);
        }

        String text = new ObjectMapper().readTree(received.get()).get("text").asText();
        assertThat(text).contains("&lt;!channel&gt; a &amp; &lt;https://x|y&gt;").doesNotContain("<");
    }
}
