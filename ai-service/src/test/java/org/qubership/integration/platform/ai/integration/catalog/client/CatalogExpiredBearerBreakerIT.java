package org.qubership.integration.platform.ai.integration.catalog.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotAuthorizedException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.chat.ToolSession;
import org.qubership.integration.platform.ai.chat.UserTokenStore;

@QuarkusTest
@QuarkusTestResource(value = CatalogExpiredBearerBreakerIT.Endpoint.class, restrictToAnnotatedClass = true)
class CatalogExpiredBearerBreakerIT {

  /** Calls at or above the client breaker's requestVolumeThreshold. */
  private static final int EXPIRED_CALLS = 4;
  /** Each retry waits 200 ms, so a retried call takes at least 400 ms; these calls must not. */
  private static final long NO_RETRY_BUDGET_MILLIS = 800;

  @Inject @RestClient CatalogRestClient catalog;

  @BeforeEach
  void resetFixture() {
    Endpoint.hits.set(0);
  }

  @AfterEach
  void unbind() {
    ToolSession.clear();
  }

  /**
   * The breaker is per method and lives as long as the Quarkus app, so this test owns getChain
   * here.
   */
  @Test
  void expiredBearerDoesNotOpenTheSharedBreakerForOtherCallers() {
    String expired = "breaker-expired";
    String live = "breaker-live";
    UserTokenStore.acquire(expired, jwt(Instant.now().getEpochSecond() - 60, "alice"));
    ToolSession.bind(expired);
    try {
      long started = System.nanoTime();
      for (int call = 1; call <= EXPIRED_CALLS; call++) {
        assertThrows(NotAuthorizedException.class, () -> catalog.getChain("chain-1"));
      }
      long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
      assertTrue(elapsedMillis < NO_RETRY_BUDGET_MILLIS, "expired calls were retried: " + elapsedMillis + " ms");
      assertEquals(0, Endpoint.hits.get());
    } finally {
      ToolSession.clear();
      UserTokenStore.clear(expired);
    }

    UserTokenStore.acquire(live, jwt(Instant.now().getEpochSecond() + 600, "bob"));
    ToolSession.bind(live);
    try {
      CatalogRestClient.ChainDto chain = catalog.getChain("chain-1");

      assertEquals("chain-1", chain.id());
      assertEquals(1, Endpoint.hits.get());
    } finally {
      ToolSession.clear();
      UserTokenStore.clear(live);
    }
  }

  private static String jwt(long exp, String subject) {
    Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
    return encoder.encodeToString("{}".getBytes(StandardCharsets.UTF_8))
        + "."
        + encoder.encodeToString(
            ("{\"exp\":" + exp + ",\"sub\":\"" + subject + "\"}").getBytes(StandardCharsets.UTF_8))
        + ".sig";
  }

  public static class Endpoint implements QuarkusTestResourceLifecycleManager {
    static final AtomicInteger hits = new AtomicInteger();
    private HttpServer server;

    @Override
    public Map<String, String> start() {
      try {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      } catch (IOException failure) {
        throw new IllegalStateException("Cannot start the catalog breaker fixture.", failure);
      }
      server.createContext("/v1/", exchange -> {
        hits.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = "{\"id\":\"chain-1\",\"name\":\"Fixture\"}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
          output.write(bytes);
        }
        exchange.close();
      });
      server.start();
      return Map.of("quarkus.rest-client.catalog-api.url",
          "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Override
    public void stop() {
      if (server != null) {
        server.stop(0);
      }
    }
  }
}
