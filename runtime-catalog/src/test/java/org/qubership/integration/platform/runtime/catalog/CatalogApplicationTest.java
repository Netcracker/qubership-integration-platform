package org.qubership.integration.platform.runtime.catalog;

import com.sun.net.httpserver.HttpServer;
import org.qubership.integration.platform.runtime.catalog.configuration.datasource.FlywayInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import javax.sql.DataSource;

import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@ContextConfiguration(classes = RuntimeCatalogApplicationRunner.class)
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = {
        "NAMESPACE=local",
        "CONSUL_ADMIN_TOKEN=not-required",
        "CONSUL_URL=http://127.0.0.1:18500",
        "spring.flyway.enabled=false",
        "springdoc.writer-with-order-by-keys=true"
})
public abstract class CatalogApplicationTest {
    @SuppressWarnings("unused")
    private static final HttpServer CONSUL_STUB = startConsulStub();

    @MockitoBean
    private DataSource dataSource;

    @MockitoBean
    private FlywayInitializer flywayInitializer;

    private static HttpServer startConsulStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 18500), 0);
            server.createContext("/", exchange -> {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
