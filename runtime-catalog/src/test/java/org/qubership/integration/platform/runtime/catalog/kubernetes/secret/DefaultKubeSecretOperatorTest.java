package org.qubership.integration.platform.runtime.catalog.kubernetes.secret;

import com.sun.net.httpserver.HttpServer;
import io.kubernetes.client.openapi.ApiClient;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DefaultKubeSecretOperatorTest {
    private static final String NAMESPACE = "qip";
    private static final String SECRET_NAME = "payments";
    private static final String SECRET_PATH = "/api/v1/namespaces/" + NAMESPACE + "/secrets/" + SECRET_NAME;
    private static final Pair<String, String> SECURED_LABEL = Pair.of("cip-variable-type", "secured");

    private HttpServer server;
    private DefaultKubeSecretOperator operator;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        ApiClient client = new ApiClient().setBasePath("http://127.0.0.1:" + server.getAddress().getPort());
        operator = new DefaultKubeSecretOperator(client, NAMESPACE);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void readsDataFromASecretWithTheSecuredLabel() {
        stubSecret("secured", "https://orders.example.com");

        assertEquals(Map.of("base", "https://orders.example.com"),
                operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    @Test
    void ignoresDataFromASecretWithADifferentLabelValue() {
        stubSecret("internal", "https://orders.example.com");

        assertEquals(Map.of(), operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    @Test
    void returnsNoDataWhenTheSecretIsMissing() {
        server.createContext(SECRET_PATH, exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(404, -1);
            }
        });

        assertEquals(Map.of(), operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    private void stubSecret(String labelValue, String url) {
        String encodedUrl = Base64.getEncoder().encodeToString(url.getBytes(StandardCharsets.UTF_8));
        byte[] response = """
                {
                  "apiVersion": "v1",
                  "kind": "Secret",
                  "metadata": {
                    "name": "payments",
                    "labels": {"cip-variable-type": "%s"}
                  },
                  "data": {"base": "%s"}
                }
                """.formatted(labelValue, encodedUrl).getBytes(StandardCharsets.UTF_8);
        server.createContext(SECRET_PATH, exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
    }
}
