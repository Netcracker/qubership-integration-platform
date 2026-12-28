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

package org.qubership.integration.platform.io.readers.system;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.chain.model.ImportEnvironment;
import org.qubership.integration.platform.chain.model.ImportSpecificationGroup;
import org.qubership.integration.platform.chain.model.ImportSystem;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemDto;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.system.V101ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.MigrationFieldStrategy;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IntegrationSystemReaderTest {

    @TempDir
    Path serviceDir;

    private FileMigrationService fileMigrationService;
    private IntegrationSystemReader reader;

    @BeforeEach
    void setUp() throws Exception {
        // Migration is exercised by its own tests; here it passes the document through unchanged.
        fileMigrationService = mock(FileMigrationService.class);
        when(fileMigrationService.migrate(any(ObjectNode.class), any())).thenAnswer(invocation -> invocation.getArgument(0));
        VersionsGetterService versionsGetterService = mock(VersionsGetterService.class);

        YAMLMapper yamlMapper = new YAMLMapper();
        reader = new IntegrationSystemReader(yamlMapper, fileMigrationService, versionsGetterService, List.of(),
                new GraphqlSpecificationParser(GraphQLCodegenConfiguration.graphqlParser(),
                        GraphQLCodegenConfiguration.graphqlOperationParserOptions(), yamlMapper));
    }

    @DisplayName("read migrates the file, deserializes it, and maps the enum, audit-user, and environment fields")
    @Test
    void readsSystemFileIntoModel() throws IOException {
        String systemYaml = """
                id: sys-1
                name: Payment System
                content:
                  description: A description
                  integrationSystemType: EXTERNAL
                  protocol: HTTP
                  createdBy:
                    id: u-1
                    username: alice
                  environments:
                    - id: env-1
                      name: Prod
                      address: http://example.org
                      sourceType: MANUAL
                  labels:
                    - prod
                """;
        Path systemFile = serviceDir.resolve("sys-1.service.qip.yaml");
        Files.writeString(systemFile, systemYaml);

        ImportSystem result = reader.read(systemFile.toFile());

        assertEquals("sys-1", result.getId());
        assertEquals("Payment System", result.getName());
        assertEquals("A description", result.getDescription());
        assertEquals(IntegrationSystemType.EXTERNAL, result.getIntegrationSystemType());
        assertEquals(OperationProtocol.HTTP, result.getProtocol());
        assertEquals("u-1", result.getCreatedBy().getId());
        assertEquals("alice", result.getCreatedBy().getUsername());
        assertEquals(1, result.getEnvironments().size());
        ImportEnvironment environment = result.getEnvironments().get(0);
        assertEquals("env-1", environment.getId());
        assertEquals("http://example.org", environment.getAddress());
        assertEquals(List.of("prod"), result.getLabels());
    }

    @DisplayName("read migrates a flat group file without a migration marker")
    @Test
    void migratesFlatGroupWithoutMigrationMarker() throws Exception {
        Path systemFile = serviceDir.resolve("sys-3.service.qip.yaml");
        Files.writeString(systemFile, """
                id: sys-3
                name: Created System
                content:
                  integrationSystemType: EXTERNAL
                """);
        Files.writeString(serviceDir.resolve("group-1.specification-group.qip.yaml"), """
                id: group-1
                name: Group
                parentId: sys-3
                """);

        YAMLMapper mapper = new YAMLMapper();
        VersionsGetterService versions = new VersionsGetterService(List.of(new MigrationFieldStrategy()));
        IntegrationSystemReader legacyReader = new IntegrationSystemReader(mapper,
                new FileMigrationService(mapper, versions, List.of()), versions,
                List.of(new V101ServiceImportFileMigration()));

        ImportSystem result = legacyReader.read(systemFile.toFile());

        assertEquals("group-1", result.getSpecificationGroups().getFirst().getId());
        assertEquals("sys-3", result.getSpecificationGroups().getFirst().getParentId());
    }

    @DisplayName("read binds current-format group and specification files from text, keeping unquoted number-like strings")
    @Test
    void keepsNumberLikeStringsInCurrentFormatSpecificationFiles() throws Exception {
        Path systemFile = serviceDir.resolve("sys-4.service.cip.yaml");
        Files.writeString(systemFile, """
                id: sys-4
                name: System
                content:
                  integrationSystemType: EXTERNAL
                """);
        Files.writeString(serviceDir.resolve("group-1.specification-group.cip.yaml"), """
                id: group-1
                name: 1.10
                content:
                  parentId: sys-4
                """);
        Files.writeString(serviceDir.resolve("model-1.specification.cip.yaml"), """
                id: model-1
                name: Model
                content:
                  parentId: group-1
                  version: 1.10
                """);

        ImportSystem result = reader.read(systemFile.toFile());

        ImportSpecificationGroup group = result.getSpecificationGroups().get(0);
        assertEquals("1.10", group.getName());
        assertEquals("1.10", group.getSystemModels().get(0).getVersion());
    }

    @DisplayName("toModel flattens the export content block onto the model")
    @Test
    void toModelFlattensContent() {
        IntegrationSystemDto dto = IntegrationSystemDto.builder()
                .id("sys-2")
                .name("Order System")
                .build();

        ImportSystem result = reader.toModel(dto);

        assertEquals("sys-2", result.getId());
        assertEquals("Order System", result.getName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"specGroup-orders.yaml", "specification-orders.yaml"})
    void malformedDocumentKeepsFileNameAndJacksonCause(String name) throws IOException {
        Path systemFile = serviceDir.resolve("orders.service.qip.yaml");
        Files.writeString(systemFile, "id: orders\ncontent: {integrationSystemType: EXTERNAL, protocol: HTTP}");
        Files.writeString(serviceDir.resolve(name), "[");

        IntegrationSystemReader.UnreadableServiceDocumentException error = assertThrows(
                IntegrationSystemReader.UnreadableServiceDocumentException.class, () -> reader.read(systemFile.toFile()));

        assertTrue(error.getMessage().contains(name), error::getMessage);
        assertInstanceOf(JacksonException.class, error.getCause());
    }

    @Test
    void readApiOwnersSkipsMalformedApiContentWhilePerServiceReadRejectsIt() throws Exception {
        for (String brokenContent : List.of("", "content: broken\n")) {
            Path dir = Files.createTempDirectory(serviceDir, "malformed-");
            Path systemFile = dir.resolve("broken-sys.external-service.cip.yaml");
            Files.writeString(systemFile, """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                    id: broken-sys
                    name: Broken System
                    content:
                      protocol: HTTP
                    """);
            Files.writeString(dir.resolve("grp-1.api-group.cip.yaml"), """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                    id: grp-1
                    name: Group 1
                    content:
                      parentId: broken-sys
                      apis:
                        - api-1
                    """);
            Files.writeString(dir.resolve("api-1.api.cip.yaml"), """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api
                    id: api-1
                    name: Broken API
                    """ + brokenContent);

            Map<String, String> owners = reader.readApiOwners(systemFile.toFile(), "broken-sys");
            assertEquals(Map.of("api-1", "grp-1"), owners);

            IllegalArgumentException perServiceError = assertThrows(IllegalArgumentException.class,
                    () -> reader.read(systemFile.toFile()));
            assertTrue(perServiceError.getMessage().contains("content object"));
        }
    }

    @Test
    void rejectsAmbiguousAsyncApiRootsAndTransportMismatchesAndValidatesDirections() throws Exception {
        String amqpSpec = """
                asyncapi: 2.6.0
                info: { title: Invoices, version: '1.0.0' }
                servers:
                  broker: { url: amqp://broker, protocol: amqp }
                channels:
                  invoices:
                    subscribe: { operationId: readInvoices }
                """;
        String kafkaSpec = """
                asyncapi: 3.0.0
                info: { title: Events, version: '1.0.0' }
                servers:
                  broker: { host: kafka:9092, protocol: kafka }
                channels:
                  events: { address: events }
                operations:
                  sendEvent: { action: send, channel: { $ref: '#/channels/events' } }
                """;

        // Multiple isRoot: true entries rejected (F250)
        Path multiRootDir = Files.createTempDirectory(serviceDir, "async-multi-root-");
        Path multiRootSys = writeAsyncApiService(multiRootDir, "svc-amqp", "AMQP", """
                  specifications:
                    - { filePath: resources/a.yaml, isRoot: true }
                    - { filePath: resources/b.yaml, isRoot: true }
                  operations:
                    - { id: op-1, type: asyncapi, channel: invoices, method: subscribe }
                """, Map.of("resources/a.yaml", amqpSpec, "resources/b.yaml", amqpSpec));
        assertThrows(ApiOwnershipException.class, () -> reader.read(multiRootSys.toFile()));

        // Multiple files with no isRoot: true rejected (F250)
        Path noRootDir = Files.createTempDirectory(serviceDir, "async-no-root-");
        Path noRootSys = writeAsyncApiService(noRootDir, "svc-amqp", "AMQP", """
                  specifications:
                    - { filePath: resources/a.yaml }
                    - { filePath: resources/b.yaml }
                  operations:
                    - { id: op-1, type: asyncapi, channel: invoices, method: subscribe }
                """, Map.of("resources/a.yaml", amqpSpec, "resources/b.yaml", amqpSpec));
        assertThrows(ApiOwnershipException.class, () -> reader.read(noRootSys.toFile()));

        // AMQP source in KAFKA service rejected (F251)
        Path amqpInKafkaDir = Files.createTempDirectory(serviceDir, "amqp-in-kafka-");
        Path amqpInKafkaSys = writeAsyncApiService(amqpInKafkaDir, "svc-kafka", "KAFKA", """
                  specifications:
                    - { filePath: resources/a.yaml, isRoot: true }
                  operations:
                    - { id: op-1, type: asyncapi, channel: invoices, method: subscribe }
                """, Map.of("resources/a.yaml", amqpSpec));
        ApiOwnershipException amqpMismatch = assertThrows(ApiOwnershipException.class,
                () -> reader.read(amqpInKafkaSys.toFile()));
        assertTrue(amqpMismatch.getMessage().contains("amqp") && amqpMismatch.getMessage().contains("KAFKA"));

        // KAFKA source in AMQP service rejected (F251)
        Path kafkaInAmqpDir = Files.createTempDirectory(serviceDir, "kafka-in-amqp-");
        Path kafkaInAmqpSys = writeAsyncApiService(kafkaInAmqpDir, "svc-amqp", "AMQP", """
                  specifications:
                    - { filePath: resources/a.yaml, isRoot: true }
                  operations:
                    - { id: op-1, type: asyncapi, channel: events, method: send }
                """, Map.of("resources/a.yaml", kafkaSpec));
        ApiOwnershipException kafkaMismatch = assertThrows(ApiOwnershipException.class,
                () -> reader.read(kafkaInAmqpSys.toFile()));
        assertTrue(kafkaMismatch.getMessage().contains("kafka") && kafkaMismatch.getMessage().contains("AMQP"));

        // Invalid direction in AsyncAPI 3.0 rejected via unified loop (F263)
        Path badDir = Files.createTempDirectory(serviceDir, "async-bad-method-");
        Path badMethodSys = writeAsyncApiService(badDir, "svc-kafka", "KAFKA", """
                  specifications:
                    - { filePath: resources/a.yaml }
                  operations:
                    - { id: op-1, type: asyncapi, channel: events, method: subscribe }
                """, Map.of("resources/a.yaml", kafkaSpec));
        ApiOwnershipException badMethod = assertThrows(ApiOwnershipException.class,
                () -> reader.read(badMethodSys.toFile()));
        assertTrue(badMethod.getMessage().contains("send or receive"));

        // Matching single unmarked AsyncAPI 3.0 Kafka source succeeds
        Path goodDir = Files.createTempDirectory(serviceDir, "async-good-");
        Path goodSys = writeAsyncApiService(goodDir, "svc-kafka", "KAFKA", """
                  specifications:
                    - { filePath: resources/a.yaml }
                  operations:
                    - { id: op-1, type: asyncapi, channel: events, method: send }
                """, Map.of("resources/a.yaml", kafkaSpec));
        ImportSystem imported = reader.read(goodSys.toFile());
        assertEquals(1, imported.getSpecificationGroups().getFirst().getSystemModels().size());
    }

    @Test
    void rejectsPersistedOpenApiQueryOperationDuringArchiveImport() throws Exception {
        Path dir = Files.createTempDirectory(serviceDir, "openapi-query-");
        Path systemFile = dir.resolve("svc-http.external-service.cip.yaml");
        Files.writeString(systemFile, """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                id: svc-http
                name: HTTP Service
                content:
                  protocol: HTTP
                """);
        Files.writeString(dir.resolve("grp-1.api-group.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: grp-1
                name: Group 1
                content:
                  parentId: svc-http
                  apis:
                    - api-1
                """);
        Files.createDirectories(dir.resolve("resources"));
        Files.writeString(dir.resolve("resources/spec.yaml"), """
                openapi: 3.2.0
                info: { title: Orders, version: '1.0.0' }
                paths:
                  /orders:
                    get: { operationId: listOrders, responses: { '200': { description: OK } } }
                """);
        Files.writeString(dir.resolve("api-1.api.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api
                id: api-1
                name: Orders API
                content:
                  version: '1.0.0'
                  specificationType: openapi
                  specifications:
                    - { filePath: resources/spec.yaml, isRoot: true }
                  operations:
                    - { id: search-orders, type: openapi, path: /orders, method: query }
                """);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> reader.read(systemFile.toFile()));
        assertTrue(error.getMessage().contains("QUERY"));
        assertTrue(V103ServiceFileMigration.RETRY_IN_LEGACY_FORMAT
                .contains("on Runtime Catalog, restart it, and retry the export."));
    }

    @Test
    void acceptsAsyncApiProtocolAliasesAndRejectsCrossTransportMismatches() throws Exception {
        String apiBody = """
                  specifications:
                    - { filePath: resources/orders.yaml, isRoot: true }
                  operations:
                    - { id: op-1, type: asyncapi, path: orders, method: subscribe }
                """;
        String specTemplate = """
                asyncapi: 2.6.0
                info: { title: Orders, version: '1.0', x-protocol: %s }
                channels:
                  orders:
                    subscribe:
                      operationId: readOrders
                      message:
                        payload: { type: integer }
                """;

        Path rabbitDir = Files.createTempDirectory(serviceDir, "async-rabbit-");
        Path rabbitSys = writeAsyncApiService(rabbitDir, "svc-amqp", "AMQP", apiBody,
                Map.of("resources/orders.yaml", specTemplate.formatted("rabbitmq")));
        assertEquals(1, reader.read(rabbitSys.toFile()).getSpecificationGroups().getFirst().getSystemModels().size());

        Path kafkaStreamsDir = Files.createTempDirectory(serviceDir, "async-kafka-streams-");
        Path kafkaStreamsSys = writeAsyncApiService(kafkaStreamsDir, "svc-kafka-streams", "KAFKA", apiBody,
                Map.of("resources/orders.yaml", specTemplate.formatted("kafka-streams")));
        assertEquals(1, reader.read(kafkaStreamsSys.toFile()).getSpecificationGroups().getFirst().getSystemModels().size());

        Path kafkaDir = Files.createTempDirectory(serviceDir, "async-kafka-");
        Path kafkaSys = writeAsyncApiService(kafkaDir, "svc-kafka", "KAFKA", apiBody,
                Map.of("resources/orders.yaml", specTemplate.formatted("kafka")));
        assertEquals(1, reader.read(kafkaSys.toFile()).getSpecificationGroups().getFirst().getSystemModels().size());

        Path mismatchDir = Files.createTempDirectory(serviceDir, "async-mismatch-");
        Path mismatchSys = writeAsyncApiService(mismatchDir, "svc-mismatch", "KAFKA", apiBody,
                Map.of("resources/orders.yaml", specTemplate.formatted("rabbitmq")));
        assertThrows(ApiOwnershipException.class, () -> reader.read(mismatchSys.toFile()));
    }

    @Test
    void readApiOwnersSkipsMalformedGroupContentWhilePerServiceReadRejectsIt() throws Exception {
        for (String groupContent : List.of("", "content: null\n")) {
            Path dir = Files.createTempDirectory(serviceDir, "malformed-group-");
            Path systemFile = dir.resolve("broken-sys.external-service.cip.yaml");
            Files.writeString(systemFile, """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                    id: broken-sys
                    name: Broken System
                    content:
                      protocol: HTTP
                    """);
            Files.writeString(dir.resolve("orders.api-group.cip.yaml"), """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                    id: orders
                    name: Orders
                    """ + groupContent);
            Files.writeString(dir.resolve("orders-1.api.cip.yaml"), """
                    $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api
                    id: orders-1
                    name: Orders 1
                    content:
                      version: '1.0.0'
                      specificationType: openapi
                      specifications: []
                      operations: []
                    """);

            Map<String, String> owners = reader.readApiOwners(systemFile.toFile(), "broken-sys");
            assertTrue(owners.isEmpty());

            IllegalArgumentException perServiceError = assertThrows(IllegalArgumentException.class,
                    () -> reader.read(systemFile.toFile()));
            assertTrue(perServiceError.getMessage().contains("content object"));
        }

        // Genuine ownership conflicts between readable groups still fail preflight even if another group is malformed.
        Path conflictDir = Files.createTempDirectory(serviceDir, "malformed-group-conflict-");
        Path conflictSys = conflictDir.resolve("conflict-sys.external-service.cip.yaml");
        Files.writeString(conflictSys, """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                id: conflict-sys
                name: Conflict System
                content:
                  protocol: HTTP
                """);
        Files.writeString(conflictDir.resolve("broken.api-group.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: broken
                name: Broken
                """);
        Files.writeString(conflictDir.resolve("g1.api-group.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: g1
                name: G1
                content:
                  parentId: conflict-sys
                  apis: [shared-api]
                """);
        Files.writeString(conflictDir.resolve("g2.api-group.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: g2
                name: G2
                content:
                  parentId: conflict-sys
                  apis: [shared-api]
                """);
        assertThrows(ApiOwnershipException.class, () -> reader.readApiOwners(conflictSys.toFile(), "conflict-sys"));
    }

    private Path writeAsyncApiService(
            Path dir, String serviceId, String protocol, String apiBody, Map<String, String> resources) throws IOException {
        Path systemFile = dir.resolve(serviceId + ".external-service.cip.yaml");
        Files.writeString(systemFile, """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                id: %s
                name: Async Service
                content:
                  protocol: %s
                """.formatted(serviceId, protocol));
        Files.writeString(dir.resolve("grp-1.api-group.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group
                id: grp-1
                name: Group 1
                content:
                  parentId: %s
                  apis:
                    - api-1
                """.formatted(serviceId));
        for (Map.Entry<String, String> entry : resources.entrySet()) {
            Path target = dir.resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, entry.getValue());
        }
        Files.writeString(dir.resolve("api-1.api.cip.yaml"), """
                $schema: http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api
                id: api-1
                name: Async API
                content:
                  version: '1.0.0'
                  specificationType: asyncapi
                """ + apiBody);
        return systemFile;
    }
}
