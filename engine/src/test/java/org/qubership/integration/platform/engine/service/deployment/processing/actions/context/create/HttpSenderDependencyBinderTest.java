package org.qubership.integration.platform.engine.service.deployment.processing.actions.context.create;

import com.sun.net.httpserver.HttpServer;
import org.apache.camel.spring.SpringCamelContext;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.deployment.update.ElementProperties;
import org.qubership.integration.platform.engine.service.debugger.metrics.MetricsStore;
import org.springframework.context.support.GenericApplicationContext;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class HttpSenderDependencyBinderTest {

    @Test
    void camelDecodesGzipResponseOnlyOnce() throws Exception {
        String body = "service response".repeat(100);
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(body.getBytes(StandardCharsets.UTF_8));
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                exchange.sendResponseHeaders(200, compressed.size());
                compressed.writeTo(exchange.getResponseBody());
            }
        });
        server.start();
        try (GenericApplicationContext application = new GenericApplicationContext()) {
            application.refresh();
            try (SpringCamelContext camel = new SpringCamelContext(application)) {
                HttpSenderDependencyBinder binder = new HttpSenderDependencyBinder(
                        mock(MetricsStore.class), null, Optional.empty(), false, null);
                binder.apply(camel, new ElementProperties("sender", Map.of()), null);
                camel.start();
                String uri = "http://127.0.0.1:" + server.getAddress().getPort() + "/?httpClientConfigurer=#sender";
                try (var producer = camel.createProducerTemplate()) {
                    assertEquals(body, producer.requestBody(uri, null, String.class));
                }
            }
        } finally {
            server.stop(0);
        }
    }
}
