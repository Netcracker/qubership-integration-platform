/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.runtime.catalog.openapi;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.runtime.catalog.configuration.datasource.FlywayInitializer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

/**
 * Generates the OpenAPI specification for this service and writes it to {@code api-spec/}
 * at the module root. Every external dependency is mocked or stubbed: the datasource and the
 * Flyway initializer are Mockito mocks, and Consul is pointed at a local HTTP stub that always
 * answers "not found," so the real controllers load into the context without any external
 * infrastructure.
 *
 * <p>Runs as part of the normal test suite, so every {@code mvn test} keeps
 * {@code api-spec/openapi.yaml} up to date. See README.md for the command to run just this test.
 */
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = {
        "NAMESPACE=local",
        "CONSUL_ADMIN_TOKEN=not-required",
        "CONSUL_URL=http://127.0.0.1:18500",
        "spring.flyway.enabled=false",
        "springdoc.writer-with-order-by-keys=true"
})
class OpenApiSpecGeneratorTest {

    private static final Path OUTPUT_DIR = Path.of("api-spec");
    @SuppressWarnings("unused")
    private static final HttpServer CONSUL_STUB = startConsulStub();

    @MockitoBean
    private DataSource dataSource;

    @MockitoBean
    private FlywayInitializer flywayInitializer;

    @LocalServerPort
    private int port;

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

    @ParameterizedTest(name = "POST {0} accepts {1} in the query or multipart form")
    @CsvSource({
            "/v1/catalog/context-system/import, systemIds",
            "/v1/catalog/import, chainCommitRequests",
            "/v1/catalog/mcp-system/import, ids",
            "/v1/common-variables/import, variablesNames",
            "/v1/import/system, systemIds",
            "/v1/import/system, deployLabel",
            "/v2/common-variables/import, variablesNames",
            "/v2/import, chainCommitRequests",
            "/v3/import, importRequest",
            "/v3/import, validateByHash"
    })
    void documentsOptionalImportParameterInBothLocations(String path, String name) {
        String rawJson = RestTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .build()
                .get()
                .uri("/v3/api-docs")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode spec = new ObjectMapper().readTree(rawJson);
        JsonNode operation = spec.path("paths").path(path).path("post");
        JsonNode form = operation.at("/requestBody/content/multipart~1form-data/schema");

        assertThat(operation.path("parameters"))
                .filteredOn(param -> "query".equals(param.path("in").asText()))
                .filteredOn(param -> name.equals(param.path("name").asText()))
                .singleElement().satisfies(param -> assertThat(param.path("required").asBoolean()).isFalse());
        assertThat(form.path("properties").has(name)).isTrue();
        assertThat(form.path("required")).extracting(JsonNode::asText).doesNotContain(name);
    }

    @Test
    @DisplayName("generate OpenAPI specification")
    void generateOpenApiSpecFile() throws IOException {
        Files.createDirectories(OUTPUT_DIR);
        Files.writeString(OUTPUT_DIR.resolve("openapi.yaml"), fetchApiDocsYaml());
    }

    @Test
    @DisplayName("serve the document as a JSON object")
    void servesApiDocsAsJsonObject() throws IOException {
        String rawJson = RestTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .build()
                .get()
                .uri("/v3/api-docs")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode document = new ObjectMapper().readTree(rawJson);
        assertThat(document.isObject()).as("/v3/api-docs returns a JSON object").isTrue();
        assertThat(document.path("paths").size()).as("/v3/api-docs documents the paths").isPositive();
    }

    @Test
    @DisplayName("describe Jackson 3 JsonNode without Jackson accessors")
    void describesJackson3JsonNodeAsUnrestrictedJson() {
        Map<String, Object> document = new Yaml().load(fetchApiDocsYaml());
        Map<String, Object> paths = (Map<String, Object>) document.get("paths");
        Map<String, Object> operationPath = (Map<String, Object>) paths.get("/v1/operations/{operationId}/specification");
        Map<String, Object> get = (Map<String, Object>) operationPath.get("get");
        Map<String, Object> responses = (Map<String, Object>) get.get("responses");
        Map<String, Object> response = (Map<String, Object>) responses.get("200");
        Map<String, Object> content = (Map<String, Object>) response.get("content");
        Map<String, Object> mediaType = (Map<String, Object>) content.get("application/json");
        Map<String, Object> schema = (Map<String, Object>) mediaType.get("schema");

        assertThat(schema.get("type")).as("JsonNode permits every JSON value type")
                .asList()
                .containsExactlyInAnyOrder("object", "array", "string", "number", "boolean", "null");
        assertThat(schema.get("items")).isEqualTo(Map.of());
        assertThat(schema).doesNotContainKeys("properties", "additionalProperties");

        Map<String, Object> components = (Map<String, Object>) document.get("components");
        Map<String, Object> schemas = (Map<String, Object>) components.get("schemas");
        assertThat(schemas).doesNotContainKey("JsonNode");

        Map<String, Object> operationDto = (Map<String, Object>) schemas.get("OperationDTO");
        Map<String, Object> properties = (Map<String, Object>) operationDto.get("properties");
        Map<String, Object> specification = (Map<String, Object>) properties.get("specification");
        assertThat(specification.get("type")).as("OperationDTO.specification permits every JSON value type")
                .asList()
                .containsExactlyInAnyOrder("object", "array", "string", "number", "boolean", "null");
        assertThat(specification.get("items")).isEqualTo(Map.of());
        assertThat(specification).doesNotContainKeys("properties", "additionalProperties");
    }

    @Test
    @DisplayName("document the canonical GET /v1/chains operation")
    void documentsCanonicalOperation() {
        Map<String, Object> chains = documentedPaths().get("/v1/chains");
        assertThat(chains).as("the /v1/chains path").isNotNull();
        assertThat(chains.get("get")).as("GET /v1/chains in the generated document").isNotNull();
    }

    @Test
    @DisplayName("hide the proxy aliases")
    void hidesProxyAliases() {
        assertThat(documentedPaths().keySet().stream()
                .filter(path -> path.startsWith("/api") || path.startsWith("/cip"))
                .toList())
                .as("proxy alias paths in the generated document")
                .isEmpty();
    }

    private String fetchApiDocsYaml() {
        return RestTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .build()
                .get()
                .uri("/v3/api-docs.yaml")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> documentedPaths() {
        Map<String, Object> document = new Yaml().load(fetchApiDocsYaml());
        return (Map<String, Map<String, Object>>) document.get("paths");
    }
}
