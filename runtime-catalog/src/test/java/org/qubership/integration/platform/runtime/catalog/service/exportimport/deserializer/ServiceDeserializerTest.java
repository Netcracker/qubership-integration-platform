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

package org.qubership.integration.platform.runtime.catalog.service.exportimport.deserializer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.revert.V101RevertMigration;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V100ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.system.V101ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.MigrationFieldInContentStrategy;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.MigrationFieldStrategy;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.VersionFieldStrategy;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader;
import org.qubership.integration.platform.parsers.configuration.SaxParserFactoryConfiguration;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlSourceException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.Output;
import org.qubership.integration.platform.parsers.model.ParsedOperation;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.SystemModelSource;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedIntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSpecification;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSpecificationSource;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSystemObject;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.IntegrationSystemDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SpecificationGroupDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemModelDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ArchiveWriter;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ExportableObjectWriterVisitor;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceSerializer;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.qubership.integration.platform.util.XmlSourceEncoding;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.xml.parsers.SAXParserFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SERVICE_YAML_NAME_POSTFIX;

/**
 * Exercises {@link ServiceDeserializer#deserializeSystem(File)} against a real exported archive.
 *
 * <p>The test builds a fully-populated system graph, serializes it with the production
 * {@link ServiceSerializer}, lays the resulting YAML and source files out on disk the way an export
 * archive is structured, and reads it back. It asserts the whole reconstructed graph: system,
 * specification group, system model, operation, and both specification sources. One source is placed
 * only under the {@code resources/} subfolder to drive the resources fallback in
 * {@code readSpecificationSource}; the other is placed directly to drive the primary lookup. It also
 * asserts each source's stored hash survives the round trip.
 */
class ServiceDeserializerTest {

    private static final String SYSTEM_ID = "system-1";
    private static final String GROUP_ID = "group-1";
    private static final String MODEL_ID = "model-1";

    private static final String FALLBACK_SOURCE_NAME = "main.wsdl";
    private static final String DIRECT_SOURCE_NAME = "types.xsd";
    private static final String FALLBACK_SOURCE_CONTENT = """
            <definitions xmlns="http://schemas.xmlsoap.org/wsdl/" xmlns:tns="urn:payments"
                         xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/" targetNamespace="urn:payments">
              <message name="Payment"/>
              <portType name="PaymentPortType">
                <operation name="createPayment"><input message="tns:Payment"/></operation>
              </portType>
              <binding name="PaymentBinding" type="tns:PaymentPortType">
                <soap:binding transport="http://schemas.xmlsoap.org/soap/http" style="document"/>
                <operation name="createPayment"><soap:operation soapAction="createPayment"/><input><soap:body use="literal"/></input></operation>
              </binding>
              <service name="Payments">
                <port name="PaymentPort" binding="tns:PaymentBinding"><soap:address location="https://payments.example.com"/></port>
              </service>
            </definitions>
            """;
    private static final String DIRECT_SOURCE_CONTENT = "<xsd>types</xsd>";

    private YAMLMapper yamlMapper;
    private FileMigrationService fileMigrationService;
    private ApplicationJsonSchemaProperties schemas;
    private OperationSchemaExtractor schemaExtractor;
    private ServiceSerializer serializer;
    private ServiceDeserializer deserializer;

    private String fallbackSourceHash;
    private String directSourceHash;

    @BeforeEach
    void setUp() throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration()));
    }

    private void initializeComponents(List<ServiceImportFileMigration> serviceMigrations) throws Exception {
        yamlMapper = new MapperAutoConfiguration().yamlExportImportMapper(true);
        schemas = new ApplicationJsonSchemaProperties();

        VersionsGetterService versionsGetterService = buildVersionsGetterService();
        fileMigrationService = new FileMigrationService(yamlMapper, versionsGetterService, List.of(new V101RevertMigration()));
        IntegrationSystemDtoMapper systemMapper = new IntegrationSystemDtoMapper(
                new ApplicationJsonSchemaProperties(), serviceMigrations);
        SpecificationGroupDtoMapper groupMapper = new SpecificationGroupDtoMapper(
                new ApplicationJsonSchemaProperties());
        SystemModelDtoMapper modelMapper = new SystemModelDtoMapper(
                new ApplicationJsonSchemaProperties());

        IntegrationSystemReader reader = new IntegrationSystemReader(
                yamlMapper, fileMigrationService, versionsGetterService, serviceMigrations,
                new GraphqlSpecificationParser(GraphQLCodegenConfiguration.graphqlParser(),
                        GraphQLCodegenConfiguration.graphqlOperationParserOptions(), yamlMapper));

        schemaExtractor = mock(OperationSchemaExtractor.class);
        SAXParserFactory factory = SaxParserFactoryConfiguration.createWsdlVersionSaxParserFactory();
        OperationSchemaExtractor actualExtractor = new OperationSchemaExtractor(List.of(new WsdlSpecificationParser(new WsdlVersionParser(factory))));
        when(schemaExtractor.readWsdlOperationLocators(anyList()))
                .thenAnswer(invocation -> actualExtractor.readWsdlOperationLocators(invocation.getArgument(0)));
        serializer = new ServiceSerializer(yamlMapper, systemMapper, groupMapper, modelMapper,
                fileMigrationService, schemaExtractor);
        deserializer = new ServiceDeserializer(reader, schemas, systemMapper, groupMapper, modelMapper);
    }

    @Test
    void deserializeSystemRecognizesTheConfiguredTypedServiceSchema(@TempDir Path archiveDir) throws Exception {
        String configured = "https://schemas.example/ExternalV1";
        schemas.setExternalService(configured);
        assertEquals(IntegrationSystemType.EXTERNAL,
                deserializer.deserializeSystem(typedServiceFile(archiveDir, configured)).getIntegrationSystemType());
    }

    @Test
    void deserializeSystemDoesNotInferTypeFromAnUnknownSchema(@TempDir Path archiveDir) throws Exception {
        File file = typedServiceFile(archiveDir, "https://schemas.example/external-service");
        assertNull(deserializer.deserializeSystem(file).getIntegrationSystemType());
    }

    private File typedServiceFile(Path archiveDir, String schema) throws Exception {
        Path file = archiveDir.resolve(SYSTEM_ID + ".service.cip.yaml");
        Files.writeString(file, """
                $schema: %s
                id: system-1
                name: Payment Service
                content: {}
                """.formatted(schema));
        return file.toFile();
    }

    @Test
    void deserializeSystemRebuildsGraphAndResolvesSourcesFromDisk(@TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        File serviceFile = writeArchive(system, archiveDir);

        IntegrationSystem result = deserializer.deserializeSystem(serviceFile);

        assertEquals(SYSTEM_ID, result.getId());
        assertEquals("Payment Service", result.getName());
        assertEquals("Handles payments", result.getDescription());
        assertEquals(OperationProtocol.SOAP, result.getProtocol());
        assertEquals(IntegrationSystemType.EXTERNAL, result.getIntegrationSystemType());
        assertEquals("payment-internal", result.getInternalServiceName());

        assertEquals(1, result.getSpecificationGroups().size());
        SpecificationGroup group = result.getSpecificationGroups().get(0);
        assertEquals(GROUP_ID, group.getId());
        assertEquals("Payment API", group.getName());
        assertEquals("Payment API group", group.getDescription());
        assertEquals("https://payments.example.com/wsdl", group.getUrl());
        assertTrue(group.isSynchronization());

        assertEquals(1, group.getSystemModels().size());
        SystemModel model = group.getSystemModels().get(0);
        assertEquals(MODEL_ID, model.getId());
        assertEquals("1.0.0", model.getName());
        assertEquals("1.0.0", model.getVersion());
        assertEquals("First revision", model.getDescription());
        assertEquals(SystemModelSource.DISCOVERED, model.getSource());
        assertFalse(model.isDeprecated());

        assertEquals(1, model.getOperations().size());
        Operation operation = model.getOperations().get(0);
        assertEquals("model-1-createPayment", operation.getId());
        assertEquals("createPayment", operation.getName());
        assertEquals("POST", operation.getMethod());
        assertEquals("/pay", operation.getPath());

        assertEquals(2, model.getSpecificationSources().size());
        SpecificationSource fallbackSource = findSource(model, FALLBACK_SOURCE_NAME);
        SpecificationSource directSource = findSource(model, DIRECT_SOURCE_NAME);

        assertTrue(fallbackSource.isMainSource());
        assertEquals(FALLBACK_SOURCE_CONTENT, fallbackSource.getSource());
        assertEquals(fallbackSourceHash, fallbackSource.getSourceHash());

        assertFalse(directSource.isMainSource());
        assertEquals(DIRECT_SOURCE_CONTENT, directSource.getSource());
        assertEquals(directSourceHash, directSource.getSourceHash());
    }

    /**
     * Locks in the legacy inline layout, where the specification groups live inside the system YAML
     * rather than in separate files. The reader maps each embedded group and stamps its parent id
     * with the owning system. It reads the inline system models a group keeps beside its
     * {@code content}, but not the ones nested inside {@code content}, which this archive uses, so
     * the group here keeps an empty model list.
     */
    @Test
    void deserializeSystemMapsLegacyInlineGroupsNestedUnderContentWithoutModels(@TempDir Path archiveDir) throws Exception {
        String legacyServiceYaml = """
                $schema: http://qubership.org/schemas/product/qip/service
                id: system-legacy
                name: Legacy Payment Service
                content:
                  description: Legacy handles payments
                  protocol: SOAP
                  integrationSystemType: EXTERNAL
                  internalServiceName: legacy-internal
                  migrations: '[100]'
                  specificationGroups:
                    - id: group-legacy
                      name: Legacy Payment API
                      content:
                        description: Legacy Payment API group
                        url: https://legacy.example.com/wsdl
                        synchronization: true
                        systemModels:
                          - id: model-legacy
                            name: 1.0.0
                            content:
                              version: 1.0.0
                              description: Legacy revision
                              source: DISCOVERED
                              specificationSources:
                                - id: source-legacy
                                  name: legacy.wsdl
                                  mainSource: true
                                  sourceHash: legacy-hash
                """;
        Path serviceFile = archiveDir.resolve("system-legacy.service.qip.yaml");
        Files.writeString(serviceFile, legacyServiceYaml);

        IntegrationSystem result = deserializer.deserializeSystem(serviceFile.toFile());

        assertEquals("system-legacy", result.getId());
        assertEquals("Legacy Payment Service", result.getName());
        assertEquals("Legacy handles payments", result.getDescription());
        assertEquals(OperationProtocol.SOAP, result.getProtocol());
        assertEquals(IntegrationSystemType.EXTERNAL, result.getIntegrationSystemType());
        assertEquals("legacy-internal", result.getInternalServiceName());

        assertEquals(1, result.getSpecificationGroups().size());
        SpecificationGroup group = result.getSpecificationGroups().get(0);
        assertEquals("group-legacy", group.getId());
        assertEquals("Legacy Payment API", group.getName());
        assertEquals("Legacy Payment API group", group.getDescription());
        assertEquals("https://legacy.example.com/wsdl", group.getUrl());
        assertTrue(group.isSynchronization());

        assertTrue(group.getSystemModels().isEmpty(),
                "Legacy inline models are not carried into the graph");
    }

    @ParameterizedTest
    @EnumSource(IntegrationSystemType.class)
    void ordinaryExportRejectsTheWholeServiceWhenASelectedVersionHasNoSource(
            IntegrationSystemType type, @TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setIntegrationSystemType(type);
        SpecificationGroup group = system.getSpecificationGroups().getFirst();
        group.getSystemModels().getFirst().setApi(true);
        SystemModel historical = addSourcelessModel(group);

        assertThatThrownBy(() -> unpackSystem(system, archiveDir, false))
                .hasMessageContainingAll(SYSTEM_ID, GROUP_ID, historical.getId(), "source", "CIP_EXPORT_LEGACY_FORMAT=true");
        try (Stream<Path> files = Files.list(archiveDir)) {
            assertEquals(0, files.count());
        }

        Path serviceFile = unpackSystem(system, archiveDir, false, Set.of(MODEL_ID));
        JsonNode service = yamlMapper.readTree(serviceFile.toFile());
        JsonNode exportedGroup = yamlMapper.readTree(serviceFile.resolveSibling(GROUP_ID + ".api-group.cip.yaml").toFile());
        JsonNode api = yamlMapper.readTree(serviceFile.resolveSibling(MODEL_ID + ".api.cip.yaml").toFile());
        assertTrue(service.path("$schema").asText().endsWith(type.name().toLowerCase(Locale.ROOT) + "-service"));
        assertTrue(service.at("/content/migrations").asText().contains("103"));
        assertFalse(service.path("content").has("integrationSystemType"));
        assertEquals(MODEL_ID, exportedGroup.at("/content/apis/0").asText());
        assertEquals(1, exportedGroup.at("/content/apis").size());
        assertFalse(api.path("content").has("parentId"));
        assertEquals("source-model-1/main.wsdl", api.at("/content/specifications/0/filePath").asText());

        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        assertEquals(type, restored.getIntegrationSystemType());
        SystemModel restoredApi = restored.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        assertTrue(restoredApi.isApi());
        assertEquals(MODEL_ID, restoredApi.getId());
        assertEquals("model-1-createPayment", restoredApi.getOperations().getFirst().getId());
    }

    @Test
    void ordinaryExportRejectsMetamodel() {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.METAMODEL);

        assertThatThrownBy(() -> serializer.serialize(system))
                .hasMessageContainingAll(SYSTEM_ID, GROUP_ID, MODEL_ID, "METAMODEL", "CIP_EXPORT_LEGACY_FORMAT=true");
    }

    @Test
    void wsdlExportMatchesSavedSchemasWhenBindingsShareAnOperationName() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        saved.setSpecification(yamlMapper.createObjectNode().put("operationId", saved.getName()));
        Map<String, JsonNode> request = Map.of("body", yamlMapper.createObjectNode().put("type", "string"));
        Map<String, JsonNode> response = Map.of("200", yamlMapper.createObjectNode().put("type", "boolean"));
        saved.setRequestSchema(request);
        saved.setResponseSchemas(response);
        stubHistoricalBindings(model, Output.SCHEMAS, List.of(
                wsdlCandidate("OtherRequest", Map.of(), response),
                wsdlCandidate("OtherResponse", request, Map.of()),
                wsdlCandidate("PaymentBinding", request, response)));

        JsonNode operation = serializer.serialize(model).getObjectNode().at("/content/operations/0");
        assertEquals(saved.getId(), operation.path("id").asText());
        assertEquals("PaymentBinding", operation.path("binding").asText());
        assertEquals("urn:payments", operation.path("bindingNamespace").asText());
    }

    private ParsedOperationImpl wsdlCandidate(String binding, Map<String, JsonNode> request, Map<String, JsonNode> response) {
        return ParsedOperationImpl.builder().name("createPayment").requestSchema(request).responseSchemas(response)
                .specification(yamlMapper.createObjectNode().put("binding", binding).put("bindingNamespace", "urn:payments").put("protocol", "SOAP"))
                .build();
    }

    private void stubHistoricalBindings(SystemModel model, Output output, List<ParsedOperation> candidates) {
        when(schemaExtractor.readHistoricalWsdlOperations(model.getSpecificationSources(), output)).thenReturn(candidates);
        when(schemaExtractor.readWsdlOperationLocators(model.getSpecificationSources())).thenReturn(Map.of("createPayment", candidates));
    }

    @Test
    void ordinaryExportRejectsAmbiguousHistoricalWsdlBinding() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        saved.setSpecification(yamlMapper.createObjectNode().put("operationId", saved.getName()));
        when(schemaExtractor.readHistoricalWsdlOperations(eq(model.getSpecificationSources()), any())).thenReturn(List.of(
                wsdlCandidate("First", Map.of(), Map.of()), wsdlCandidate("Second", Map.of(), Map.of())));

        assertThatThrownBy(() -> serializer.serialize(model))
                .hasMessageContainingAll(SYSTEM_ID, GROUP_ID, MODEL_ID, "WSDL binding", "CIP_EXPORT_LEGACY_FORMAT=true");
    }

    @Test
    void wsdlExportRestoresTheBindingByOperationIdWhenNamesMatch() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        String operationId = "model-1-createPayment-1";
        saved.setId(operationId);
        saved.setSpecification(null);
        stubHistoricalBindings(model, Output.LOCATORS, List.of(
                wsdlCandidate("FirstBinding", Map.of(), Map.of()),
                wsdlCandidate("SecondBinding", Map.of(), Map.of())));

        JsonNode operation = serializer.serialize(model).getObjectNode().at("/content/operations/0");

        assertEquals(operationId, operation.path("id").asText());
        assertEquals("SecondBinding", operation.path("binding").asText());
    }

    @Test
    void wsdlExportRestoresTheBindingByNameForAnOpaqueId() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        saved.setId("imported-id");
        saved.setSpecification(null);
        stubHistoricalBindings(model, Output.LOCATORS, List.of(wsdlCandidate("PaymentBinding", Map.of(), Map.of())));

        JsonNode operation = serializer.serialize(model).getObjectNode().at("/content/operations/0");
        assertEquals("imported-id", operation.path("id").asText());
        assertEquals("PaymentBinding", operation.path("binding").asText());
        assertEquals("SOAP", operation.path("protocol").asText());
    }

    @Test
    void ordinaryExportPreservesUnreadableHistoricalWsdlSourceReason() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        saved.setSpecification(yamlMapper.createObjectNode().put("operationId", saved.getName()));
        when(schemaExtractor.readHistoricalWsdlOperations(eq(model.getSpecificationSources()), any()))
                .thenThrow(new MissingWsdlSourceException("types/order.xsd"));

        assertThatThrownBy(() -> serializer.serialize(model))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(
                        SYSTEM_ID, GROUP_ID, MODEL_ID,
                        "Referenced WSDL source 'types/order.xsd' is missing",
                        "Restore the source or correct its reference in the importing WSDL or XSD.")
                .hasMessageNotContaining("WSDL binding");
    }

    @Test
    void ordinaryExportReportsAmbiguousBindingForReadableHistoricalWsdl() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation saved = model.getOperations().getFirst();
        saved.setSpecification(yamlMapper.createObjectNode().put("operationId", saved.getName()));
        when(schemaExtractor.readHistoricalWsdlOperations(eq(model.getSpecificationSources()), any())).thenReturn(List.of(
                wsdlCandidate("FirstBinding", Map.of(), Map.of()),
                wsdlCandidate("SecondBinding", Map.of(), Map.of())));

        assertThatThrownBy(() -> serializer.serialize(model))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(MODEL_ID, saved.getId(), "WSDL binding");
    }

    @Test
    void legacyExportUnmatchedOperationReportsCorrectionInsteadOfRestoringSources() {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.setApi(true);
        Operation saved = model.getOperations().getFirst();
        when(schemaExtractor.resolveAll(model)).thenThrow(
                new OperationSchemaExtractor.OperationNotMatchedException(
                        saved.getId(), "openapi.yaml",
                        "Cannot read source files [openapi.yaml] for operation '" + saved.getId()
                                + "'. The source has no matching operation"));

        assertThatThrownBy(() -> serializer.serialize(system, null, true))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessage("Cannot export service " + SYSTEM_ID + ", API group " + GROUP_ID + ", version " + MODEL_ID
                        + ". Operation " + saved.getId() + " does not match an operation in openapi.yaml. "
                        + "Correct the operation in the API version or in openapi.yaml, then retry the export.");
    }

    @Test
    void sharedArchivePathRequiresIdenticalSourceBytes() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        SpecificationSource first = model.getSpecificationSources().getFirst();
        SpecificationSource second = model.getSpecificationSources().getLast();
        first.setArchiveFilePath("shared/types.xsd");
        second.setArchiveFilePath("shared/types.xsd");

        assertThatThrownBy(() -> serializer.serialize(model)).isInstanceOf(ServiceFormatException.class)
                .hasMessageContaining("shared/types.xsd");
        second.setSource(first.getSource());
        assertEquals(1, serializer.serialize(model).getSpecificationSources().size());
    }

    @Test
    void apiWithoutSourcesReportsItsId() {
        SystemModel model = buildSystemGraph().getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.setApi(true);
        model.getSpecificationSources().clear();
        assertThatThrownBy(() -> serializer.serialize(model))
                .hasMessageContaining(MODEL_ID);
    }

    @Test
    void apiExportReadsTheSpecificationVersionFromTheRootSource() {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.getSpecificationSources().getFirst().setMainSource(false);
        SpecificationSource root = model.getSpecificationSources().getLast();
        root.setMainSource(true);
        root.setSource("swagger: '2.0'");

        assertEquals("2.0", serializer.serialize(model).getObjectNode().at("/content/specificationVersion").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HTTP", "GRAPHQL"})
    void anApiWithMissingSourceRecommendsRestoration(String protocol) {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.valueOf(protocol));
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.setApi(true);
        model.getSpecificationSources().getFirst().setSource(null);

        assertThatThrownBy(() -> serializer.serialize(system, null, false))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContaining("usedSystemModelId")
                .hasMessageNotContaining("usedSystemModelIds")
                .hasMessageContaining("Restore the API sources")
                .hasMessageNotContaining("CIP_EXPORT_LEGACY_FORMAT=true");
    }

    @Test
    void refusesToExportCompetingHistoricalOpenApiRoots() {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.getSpecificationSources().forEach(source -> source.setMainSource(true));

        assertThatThrownBy(() -> serializer.serialize(system, null, false))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(MODEL_ID, "multiple main sources", "CIP_EXPORT_LEGACY_FORMAT=true");
    }

    @Test
    void refusesTypedOpenApiWithTwoExplicitRootsBeforeImport(@TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Payments\ncontent: { protocol: HTTP }\n");
        writeGroup(directory.resolve("checkout-group.api-group.cip.yaml"), "checkout-group");
        writeFile(directory.resolve("payments-v2.api.cip.yaml"), """
                id: payments-v2
                name: Version 2
                content:
                  specificationType: openapi
                  specifications:
                    - {filePath: orders.yaml, isRoot: true}
                    - {filePath: payments.yaml, isRoot: true}
                """);

        File serviceFile = service.toFile();
        assertThat(deserializer.readApiOwners(serviceFile, "service")).containsEntry("payments-v2", "checkout-group");
        assertThatThrownBy(() -> deserializer.deserializeSystem(serviceFile))
                .isInstanceOf(ApiOwnershipException.class).hasMessageContainingAll("payments-v2", "multiple OpenAPI roots");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void serviceArchivesPreserveColonInTheGraphqlSourceName(boolean legacy, @TempDir Path directory) throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration(), new V101ServiceImportFileMigration()));
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.GRAPHQL);
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.getSpecificationSources().removeLast();
        SpecificationSource source = model.getSpecificationSources().getFirst();
        source.setName("orders:v1.graphql");
        source.setSource("type Query { payments: String }");

        Path service = unpackSystem(system, directory, legacy);
        IntegrationSystem restored = deserializer.deserializeSystem(service.toFile());

        SpecificationSource imported = restored.getSpecificationGroups().getFirst().getSystemModels().getFirst().getSpecificationSources().getFirst();
        assertEquals(source.getName(), imported.getName());
        assertEquals(source.getSource(), imported.getSource());
    }

    @ParameterizedTest
    @ValueSource(strings = {"api", "api-group"})
    void reportsTheFileAndLineForInvalidYamlInOwnershipPreflight(String kind, @TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Payments\ncontent: { protocol: HTTP }\n");
        String invalidFile = "payments." + kind + ".cip.yaml";
        writeFile(directory.resolve(invalidFile), "id: payments\ncontent: [\n");

        File serviceFile = service.toFile();
        assertThatThrownBy(() -> deserializer.readApiOwners(serviceFile, "service"))
                .isInstanceOf(ApiOwnershipException.class).hasMessageContainingAll(invalidFile, "invalid YAML", "line");
    }

    @Test
    void legacyExportRetainsHistoricalSchemasAndIdentifiers(@TempDir Path archiveDir) throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration(), new V101ServiceImportFileMigration()));
        IntegrationSystem system = buildSystemGraph();
        addSourcelessModel(system.getSpecificationGroups().getFirst());

        Path serviceFile = unpackSystem(system, archiveDir, true);
        Path directory = serviceFile.getParent();
        JsonNode service = yamlMapper.readTree(serviceFile.toFile());
        assertEquals("EXTERNAL", service.path("integrationSystemType").asText());
        assertTrue(Files.exists(directory.resolve("specGroup-group-1.yaml")));
        JsonNode specification = yamlMapper.readTree(directory.resolve("specification-historical-model.yaml").toFile());
        assertEquals(GROUP_ID, specification.path("parentId").asText());
        assertEquals(yamlMapper.createObjectNode(), specification.at("/operations/0/requestSchema"));

        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        assertEquals(2, restored.getSpecificationGroups().getFirst().getSystemModels().size());
        assertTrue(restored.getSpecificationGroups().getFirst().getSystemModels().stream()
                .noneMatch(SystemModel::isApi));
    }

    @ParameterizedTest
    @ValueSource(strings = {"payments.api.v2", "payments.api-group.v2", "payments.service.v2"})
    void legacyNamesCanIncludeDocumentSuffixes(String serviceId, @TempDir Path archiveDir) throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration(), new V101ServiceImportFileMigration()));
        IntegrationSystem system = buildSystemGraph();
        system.setId(serviceId);
        SpecificationGroup group = system.getSpecificationGroups().getFirst();
        group.setId("orders.api.v2");
        group.setName("orders.api.v2");

        Path serviceFile = unpackSystem(system, archiveDir, true);

        assertEquals(serviceId, ExportImportUtils.extractSystemIdFromFileName(serviceFile.toFile()));
        assertThat(deserializer.readApiOwners(serviceFile.toFile(), serviceId)).isEmpty();
        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        SpecificationGroup restoredGroup = restored.getSpecificationGroups().getFirst();
        assertEquals(group.getId(), restoredGroup.getId());
        assertEquals(MODEL_ID, restoredGroup.getSystemModels().getFirst().getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"partner%eu", "partner%25eu"})
    void legacyArchiveUsesTheServiceIdForImportInstructions(String id, @TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setId(id);
        Path file = unpackSystem(system, archiveDir, true);

        assertEquals("service-" + id + ".yaml", file.getFileName().toString());
        assertEquals(id, ExportImportUtils.extractSystemIdFromFileName(file.toFile()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ISO-8859-1", "UTF-16"})
    void rejectsLegacyXmlThatTheOldReaderCannotDecode(String encoding, @TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        byte[] source = ("<?xml version=\"1.0\" encoding=\"" + encoding + "\"?><schema>Québec</schema>")
                .getBytes(java.nio.charset.Charset.forName(encoding));
        model.getSpecificationSources().getLast().setSource(XmlSourceEncoding.fromBytes(source));

        assertThatThrownBy(() -> unpackSystem(system, archiveDir, true))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(SYSTEM_ID, GROUP_ID, MODEL_ID, "UTF-8", DIRECT_SOURCE_NAME);
        Path service = unpackSystem(system, archiveDir, false);
        assertArrayEquals(source, Files.readAllBytes(service.resolveSibling("resources/source-model-1/types.xsd")));
    }

    @Test
    void refusesToExportAHistoricalSoapOperationWithAStaleBinding() {
        IntegrationSystem system = buildSystemGraph();
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation operation = model.getOperations().getFirst();
        operation.setSpecification(yamlMapper.createObjectNode().put("protocol", "SOAP").put("binding", "RetiredBinding"));

        assertThatThrownBy(() -> serializer.serialize(system, null, false))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(operation.getId(), "no unique match", "CIP_EXPORT_LEGACY_FORMAT=true");
    }

    @Test
    void refusesToImportASoapApiAfterItsSourceBindingIsRenamed(@TempDir Path directory) throws Exception {
        Path service = unpackSystem(buildSystemGraph(), directory, false);
        Path wsdl = service.resolveSibling("resources/source-model-1/main.wsdl");
        Files.writeString(wsdl, Files.readString(wsdl).replace("PaymentBinding", "OrdersBinding"));

        assertThatThrownBy(() -> deserializer.deserializeSystem(service.toFile()))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll("model-1-createPayment", "no unique match");
    }

    @ParameterizedTest
    @ValueSource(strings = {"operation", "operationList"})
    void refusesToImportASoapApiWithAMisspelledOperationList(String field, @TempDir Path directory) throws Exception {
        Path service = unpackSystem(buildSystemGraph(), directory, false);
        Path api = service.resolveSibling(MODEL_ID + ".api.cip.yaml");
        ObjectNode document = (ObjectNode) yamlMapper.readTree(api.toFile());
        ObjectNode content = document.withObjectProperty("content");
        content.set(field, content.remove("operations"));
        yamlMapper.writeValue(api.toFile(), document);

        assertThatThrownBy(() -> deserializer.deserializeSystem(service.toFile()))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll("content." + field, MODEL_ID, "content.operations");
    }

    @ParameterizedTest
    @ValueSource(strings = {"openapi", "graphql"})
    void exportsASingleSourceWithoutARootFlag(String format, @TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol("openapi".equals(format) ? OperationProtocol.HTTP : OperationProtocol.GRAPHQL);
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        model.getSpecificationSources().removeLast();
        SpecificationSource source = model.getSpecificationSources().getFirst();
        source.setMainSource(false);
        source.setArchiveFilePath("resources/source-model-1/main.yaml");
        source.setSource("openapi".equals(format) ? "openapi: 3.0.3" : "type Query { payments: String }");

        Path service = unpackSystem(system, archiveDir, false);
        JsonNode api = yamlMapper.readTree(service.resolveSibling(MODEL_ID + ".api.cip.yaml").toFile());

        assertEquals(format, api.at("/content/specificationType").asText());
        assertEquals("source-model-1/main.yaml", api.at("/content/specifications/0/filePath").asText());
        assertTrue(api.at("/content/specifications/0/isRoot").asBoolean());
        assertArrayEquals(source.getSource().getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(service.resolveSibling("resources/source-model-1/main.yaml")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void serviceArchiveKeepsWhitespaceOnlySourceBytes(boolean legacy, @TempDir Path archiveDir) throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration(), new V101ServiceImportFileMigration()));
        IntegrationSystem system = buildSystemGraph();
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        String whitespace = " \r\n";
        model.getSpecificationSources().getLast().setSource(whitespace);

        Path serviceFile = unpackSystem(system, archiveDir, legacy);

        String path = (legacy ? "" : "resources/") + "source-model-1/types.xsd";
        assertArrayEquals(whitespace.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(serviceFile.resolveSibling(path)));
        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        assertThat(restored.getSpecificationGroups().getFirst().getSystemModels().getFirst().getSpecificationSources())
                .anySatisfy(source -> {
                    assertEquals(DIRECT_SOURCE_NAME, source.getName());
                    assertEquals(whitespace, source.getSource());
                });
    }

    @Test
    void archiveFileNamesPreserveIdsWithPunctuationInTheDocuments(@TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setId("payments:eu");
        SpecificationGroup group = system.getSpecificationGroups().getFirst();
        group.setId("payments:apis");
        SystemModel model = group.getSystemModels().getFirst();
        model.setId("payments:v2");

        Path serviceFile = unpackSystem(system, archiveDir, false);

        assertEquals(archiveDir.resolve("services/payments%3Aeu/payments%3Aeu.service.cip.yaml"), serviceFile);
        assertTrue(Files.isRegularFile(serviceFile.resolveSibling("payments%3Aapis.api-group.cip.yaml")));
        assertTrue(Files.isRegularFile(serviceFile.resolveSibling("payments%3Av2.api.cip.yaml")));
        assertEquals(system.getId(), ExportImportUtils.extractSystemIdFromFileName(serviceFile.toFile()));
        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        SpecificationGroup restoredGroup = restored.getSpecificationGroups().getFirst();
        assertEquals(group.getId(), restoredGroup.getId());
        assertEquals(model.getId(), restoredGroup.getSystemModels().getFirst().getId());
    }

    @Test
    void legacyExportWritesSchemasDerivedForAnApi(@TempDir Path archiveDir) throws Exception {
        initializeComponents(List.of(new V100ServiceImportFileMigration(), new V101ServiceImportFileMigration()));
        IntegrationSystem system = buildSystemGraph();
        SystemModel api = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        api.setApi(true);
        Operation operation = api.getOperations().getFirst();
        operation.setSpecification(null);
        JsonNode request = yamlMapper.createObjectNode().put("type", "string");
        JsonNode response = yamlMapper.createObjectNode().put("type", "integer");
        JsonNode responseMedia = yamlMapper.createObjectNode().set("application/json", response);
        JsonNode specification = yamlMapper.createObjectNode().put("summary", "Create a payment");
        when(schemaExtractor.resolveAll(api)).thenReturn(Map.of(operation.getId(),
                new OperationSchemaExtractor.Schemas(specification, Map.of("application/json", request), Map.of("201", responseMedia))));

        Path serviceFile = unpackSystem(system, archiveDir, true);
        JsonNode file = yamlMapper.readTree(serviceFile.resolveSibling("specification-" + MODEL_ID + ".yaml").toFile());
        JsonNode exportedOperation = file.at("/operations/0");
        assertEquals(operation.getId(), exportedOperation.path("id").asText());
        assertEquals(request, exportedOperation.path("requestSchema").path("application/json"));
        assertEquals(response, exportedOperation.at("/responseSchemas/201/application~1json"));
        assertEquals(specification, exportedOperation.path("specification"));

        IntegrationSystem restored = deserializer.deserializeSystem(serviceFile.toFile());
        SystemModel restoredSpecification = restored.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        assertFalse(restoredSpecification.isApi());
        assertEquals(Map.of("application/json", request), restoredSpecification.getOperations().getFirst().getRequestSchema());
    }

    @Test
    void legacyExportRejectsAnApiWhoseOperationSchemasCannotBeDerived(@TempDir Path archiveDir) {
        IntegrationSystem system = buildSystemGraph();
        SystemModel api = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        api.setApi(true);
        when(schemaExtractor.resolveAll(api)).thenReturn(Map.of());

        assertThatThrownBy(() -> unpackSystem(system, archiveDir, true))
                .hasMessageContainingAll(SYSTEM_ID, GROUP_ID, MODEL_ID, api.getOperations().getFirst().getId());
    }

    @Test
    void legacyExportUsesResolvedOpenApiReferencesAndKeepsEditedMetadata(@TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        SystemModel api = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        api.setApi(true);
        Operation operation = api.getOperations().getFirst();
        ObjectNode stored = yamlMapper.createObjectNode().put("summary", "Edited summary");
        stored.putArray("parameters").addObject().putObject("schema").put("$ref", "#/components/schemas/code_2");
        ((ArrayNode) stored.get("parameters")).addObject().putObject("schema").put("$ref", "#/components/schemas/Edited");
        stored.putObject("x-example").put("$ref", "#/components/schemas/code_2");
        operation.setSpecification(stored);
        ObjectNode resolved = stored.deepCopy().put("summary", "Original summary");
        resolved.putObject("x-example").put("$ref", "#/components/schemas/code_1");
        ((ObjectNode) resolved.at("/parameters/1/schema")).put("$ref", "#/components/schemas/Original");
        ((ObjectNode) resolved.at("/parameters/0/schema")).put("$ref", "#/components/schemas/code_1");
        when(schemaExtractor.resolveAll(api)).thenReturn(Map.of(operation.getId(),
                new OperationSchemaExtractor.Schemas(resolved, Map.of(), Map.of())));

        Path file = unpackSystem(system, archiveDir, true).resolveSibling("specification-" + MODEL_ID + ".yaml");
        JsonNode fragment = yamlMapper.readTree(file.toFile()).at("/operations/0/specification");
        assertEquals("#/components/schemas/code_1", fragment.at("/parameters/0/schema/$ref").asText());
        assertEquals("#/components/schemas/Edited", fragment.at("/parameters/1/schema/$ref").asText());
        assertEquals("Edited summary", fragment.path("summary").asText());
        assertEquals("#/components/schemas/code_2", fragment.at("/x-example/$ref").asText());
    }

    @ParameterizedTest
    @EnumSource(value = OperationProtocol.class, names = {"HTTP", "KAFKA"})
    void editedOperationMetadataSurvivesProjectImportAndExport(OperationProtocol protocol, @TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(protocol);
        ModelFiles files = prepareOperationMetadataProject(system, archiveDir);
        files.operation().put("summary", "Revised summary");
        if (protocol == OperationProtocol.HTTP) {
            files.operation().put("isDeprecated", true);
        }
        yamlMapper.writeValue(files.apiFile().toFile(), files.document());

        IntegrationSystem restored = deserializer.deserializeSystem(files.serviceFile().toFile());
        Path exported = unpackSystem(restored, archiveDir.resolve("reexport"), false);
        JsonNode operation = yamlMapper.readTree(exported.resolveSibling(MODEL_ID + ".api.cip.yaml").toFile())
                .at("/content/operations/0");

        assertEquals("Revised summary", operation.path("summary").asText());
        assertEquals("Revised summary", operation.at("/specification/summary").asText());
        if (protocol == OperationProtocol.HTTP) {
            assertTrue(operation.path("isDeprecated").asBoolean());
            assertTrue(operation.at("/specification/deprecated").asBoolean());
        }
    }

    @Test
    void reportsTheExpectedAndActualOperationTypesOnApiImport(@TempDir Path archiveDir) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        ModelFiles files = prepareOperationMetadataProject(system, archiveDir);
        files.operation().put("type", "graphql");
        yamlMapper.writeValue(files.apiFile().toFile(), files.document());

        assertThatThrownBy(() -> deserializer.deserializeSystem(files.serviceFile().toFile()))
                .hasCauseInstanceOf(IllegalArgumentException.class)
                .hasMessageContainingAll("openapi", "graphql", files.operation().path("id").asText());
    }

    private ModelFiles prepareOperationMetadataProject(IntegrationSystem system, Path archiveDir) throws Exception {
        Operation operation = system.getSpecificationGroups().getFirst().getSystemModels().getFirst().getOperations().getFirst();
        operation.setSpecification(yamlMapper.createObjectNode().put("summary", "Original summary").put("deprecated", false));
        Path serviceFile = unpackSystem(system, archiveDir, false);
        Path apiFile = serviceFile.resolveSibling(MODEL_ID + ".api.cip.yaml");
        ObjectNode document = (ObjectNode) yamlMapper.readTree(apiFile.toFile());
        return new ModelFiles(serviceFile, apiFile, document, (ObjectNode) document.at("/content/operations/0"));
    }

    private record ModelFiles(Path serviceFile, Path apiFile, ObjectNode document, ObjectNode operation) { }

    @Test
    void ownershipIsReadFromTheGroupWithOpaqueIds(@TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, """
                id: service
                name: Payments
                "$schema": http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service
                content:
                  protocol: HTTP
                """);
        writeFile(directory.resolve("payments-v2.api.cip.yaml"), """
                id: payments-v2
                name: 1.10
                content:
                  version: 1.10
                  specificationType: openapi
                  specifications:
                    - filePath: source-payments-v2/openapi.yaml
                      isRoot: true
                  operations:
                    - id: get-customer
                      name: getCustomer
                      type: openapi
                      path: /customer
                      method: get
                """);
        writeFile(directory.resolve("resources/source-payments-v2/openapi.yaml"), "openapi: 3.0.3");

        File serviceFile = service.toFile();
        ApiOwnershipException noGroup = assertThrows(ApiOwnershipException.class,
                () -> deserializer.readApiOwners(serviceFile, "service"));
        assertTrue(noGroup.getMessage().contains("payments-v2"));
        writeGroup(directory.resolve("checkout-group.specification-group.cip.yaml"), "checkout-group");
        writeGroup(directory.resolve("refunds-group.api-group.cip.yaml"), "refunds-group");

        ApiOwnershipException bothGroups = assertThrows(ApiOwnershipException.class,
                () -> deserializer.deserializeSystem(serviceFile));
        assertThat(bothGroups).hasMessageContainingAll("payments-v2", "checkout-group", "refunds-group");

        Files.delete(directory.resolve("refunds-group.api-group.cip.yaml"));
        IntegrationSystem restored = deserializer.deserializeSystem(service.toFile());
        SystemModel api = restored.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        assertEquals("1.10", api.getVersion());
        assertEquals("payments-v2", api.getId());
        assertEquals("get-customer", api.getOperations().getFirst().getId());
        assertEquals("GET", api.getOperations().getFirst().getMethod());
        assertEquals("openapi: 3.0.3", api.getSpecificationSources().getFirst().getSource());
        assertEquals("source-payments-v2/openapi.yaml", api.getSpecificationSources().getFirst().getArchiveFilePath());
    }

    @Test
    void refusesAnApiGroupThatReferencesAMissingVersion(@TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Payments\ncontent: { protocol: HTTP }\n");
        writeGroup(directory.resolve("checkout-group.api-group.cip.yaml"), "checkout-group");

        File serviceFile = service.toFile();
        assertThatThrownBy(() -> deserializer.readApiOwners(serviceFile, "service"))
                .isInstanceOf(ApiOwnershipException.class).hasMessageContainingAll("checkout-group", "payments-v2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"GRAPHQL", "SOAP"})
    void refusesAnApiWhoseFormatDiffersFromItsService(String protocol, @TempDir Path directory) throws Exception {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        ModelFiles files = prepareOperationMetadataProject(system, directory);
        String service = Files.readString(files.serviceFile()).replace("protocol: HTTP", "protocol: " + protocol);
        Files.writeString(files.serviceFile(), service);

        File serviceFile = files.serviceFile().toFile();
        assertThatThrownBy(() -> deserializer.deserializeSystem(serviceFile))
                .isInstanceOf(ApiOwnershipException.class).hasMessageContainingAll(MODEL_ID, "openapi", protocol);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsExportWhenEquivalentDotSegmentPathsHaveDistinctBytes(boolean legacy) {
        IntegrationSystem system = buildSystemGraph();
        system.setProtocol(OperationProtocol.HTTP);
        SpecificationGroup group = system.getSpecificationGroups().getFirst();
        SystemModel first = group.getSystemModels().getFirst();
        first.getSpecificationSources().clear();
        SpecificationSource firstSource = SpecificationSource.builder()
                .id("s1")
                .name("openapi.yaml")
                .archiveFilePath("source-orders/./openapi.yaml")
                .isMainSource(true)
                .source("openapi: 3.0.3\ninfo: {title: First, version: '1.0'}\npaths: {}\n")
                .build();
        firstSource.setSystemModel(first);
        first.addProvidedSpecificationSource(firstSource);

        SystemModel second = SystemModel.builder()
                .id("orders-v2")
                .name("2.0")
                .version("2.0")
                .api(true)
                .specificationGroup(group)
                .build();
        SpecificationSource secondSource = SpecificationSource.builder()
                .id("s2")
                .name("openapi.yaml")
                .archiveFilePath("source-orders/openapi.yaml")
                .isMainSource(true)
                .source("openapi: 3.0.3\ninfo: {title: Second, version: '2.0'}\npaths: {}\n")
                .build();
        secondSource.setSystemModel(second);
        second.addProvidedSpecificationSource(secondSource);
        group.addSystemModel(second);

        assertThatThrownBy(() -> serializer.serialize(system, null, legacy))
                .isInstanceOf(ServiceFormatException.class)
                .hasMessageContainingAll(MODEL_ID, "orders-v2", "source-orders/openapi.yaml");
    }

    @ParameterizedTest
    @ValueSource(strings = {"send", "receive"})
    void rejectsAsyncApi2OperationWithAsyncApi3Method(String invalidMethod, @TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Events\ncontent: { protocol: KAFKA }\n");
        writeGroup(directory.resolve("events-group.api-group.cip.yaml"), "events-group");
        writeFile(directory.resolve("payments-v2.api.cip.yaml"), """
                id: payments-v2
                name: Version 2
                content:
                  specificationType: asyncapi
                  specificationVersion: '2.6.0'
                  specifications:
                    - {filePath: orders.yaml, isRoot: true}
                  operations:
                    - {id: op-1, name: op1, type: asyncapi, channel: orders, method: %s}
                """.formatted(invalidMethod));
        writeFile(directory.resolve("resources/orders.yaml"), """
                asyncapi: 2.6.0
                info: {title: Orders, version: '1.0.0'}
                channels:
                  orders:
                    publish:
                      message: {payload: {type: string}}
                """);

        assertThatThrownBy(() -> deserializer.deserializeSystem(service.toFile()))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll("2.6.0", "op-1", "publish or subscribe");
    }

    @Test
    void rejectsWsdlApiWithoutExplicitRoot(@TempDir Path directory) throws Exception {
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Soap\ncontent: { protocol: SOAP }\n");
        writeGroup(directory.resolve("soap-group.api-group.cip.yaml"), "soap-group");
        writeFile(directory.resolve("payments-v2.api.cip.yaml"), """
                id: payments-v2
                name: Version 2
                content:
                  specificationType: wsdl
                  specifications:
                    - {filePath: service.wsdl}
                  operations:
                    - {id: op-1, name: getOrder, type: wsdl, binding: OrdersBinding, protocol: SOAP}
                """);
        writeFile(directory.resolve("resources/service.wsdl"), "<definitions/>");

        assertThat(deserializer.readApiOwners(service.toFile(), "service")).containsEntry("payments-v2", "soap-group");
        assertThatThrownBy(() -> deserializer.deserializeSystem(service.toFile()))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll("payments-v2", "no WSDL root");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOAP", "GRAPHQL"})
    void rejectsWsdlAndGraphqlOperationsWithoutName(String protocol, @TempDir Path directory) throws Exception {
        boolean soap = "SOAP".equals(protocol);
        Path service = directory.resolve("service.service.cip.yaml");
        writeFile(service, "id: service\nname: Service\ncontent: { protocol: " + protocol + " }\n");
        writeGroup(directory.resolve("group.api-group.cip.yaml"), "group");
        String specType = soap ? "wsdl" : "graphql";
        String file = soap ? "service.wsdl" : "schema.graphql";
        String opLine = soap
                ? "{id: op-1, type: wsdl, binding: OrdersBinding, protocol: SOAP}"
                : "{id: op-1, type: graphql, operationType: query}";
        writeFile(directory.resolve("payments-v2.api.cip.yaml"), """
                id: payments-v2
                name: Version 2
                content:
                  specificationType: %s
                  specifications:
                    - {filePath: %s, isRoot: true}
                  operations:
                    - %s
                """.formatted(specType, file, opLine));
        writeFile(directory.resolve("resources/" + file), soap ? "<definitions/>" : "type Query { order: String }");

        assertThatThrownBy(() -> deserializer.deserializeSystem(service.toFile()))
                .isInstanceOf(ApiOwnershipException.class)
                .hasMessageContainingAll("payments-v2", "op-1", "non-blank name");
    }

    private static void writeGroup(Path path, String id) throws Exception {
        writeFile(path, """
                id: %s
                name: %s
                content:
                  parentId: service
                  apis: [payments-v2]
                """.formatted(id, id));
    }

    private SystemModel addSourcelessModel(SpecificationGroup group) {
        SystemModel historical = SystemModel.builder()
                .id("historical-model")
                .name("0.9")
                .version("0.9")
                .build();
        historical.addProvidedOperation(Operation.builder()
                .id("historical-operation")
                .name("oldOperation")
                .method("POST")
                .path("/historical")
                .requestSchema(Map.of())
                .responseSchemas(Map.of("200", yamlMapper.createObjectNode().put("type", "object")))
                .build());
        group.addSystemModel(historical);
        return historical;
    }

    private Path unpackSystem(IntegrationSystem system, Path archiveDir, boolean legacy) throws Exception {
        return unpackSystem(system, archiveDir, legacy, null);
    }

    private Path unpackSystem(IntegrationSystem system, Path archiveDir, boolean legacy, Set<String> selectedVersions) throws Exception {
        ReflectionTestUtils.setField(fileMigrationService, "isLegacyExport", legacy);
        ExportableObjectWriterVisitor visitor = new ExportableObjectWriterVisitor(yamlMapper);
        ReflectionTestUtils.setField(visitor, "isLegacyExport", legacy);
        byte[] zip = new ArchiveWriter(visitor).writeArchive(List.of(serializer.serialize(system, selectedVersions, legacy)));
        List<File> files = ExportImportUtils.extractSystemsFromZip(
                new ByteArrayInputStream(zip), archiveDir.toString(), SERVICE_YAML_NAME_POSTFIX);
        assertEquals(1, files.size());
        return files.getFirst().toPath();
    }

    private static VersionsGetterService buildVersionsGetterService() {
        MigrationFieldStrategy migrationFieldStrategy = new MigrationFieldStrategy();
        return new VersionsGetterService(List.of(
                new MigrationFieldInContentStrategy(migrationFieldStrategy),
                migrationFieldStrategy,
                new VersionFieldStrategy()));
    }

    private IntegrationSystem buildSystemGraph() {
        IntegrationSystem system = IntegrationSystem.builder()
                .id(SYSTEM_ID)
                .name("Payment Service")
                .description("Handles payments")
                .protocol(OperationProtocol.SOAP)
                .integrationSystemType(IntegrationSystemType.EXTERNAL)
                .internalServiceName("payment-internal")
                .build();

        SpecificationGroup group = SpecificationGroup.builder()
                .id(GROUP_ID)
                .name("Payment API")
                .description("Payment API group")
                .url("https://payments.example.com/wsdl")
                .synchronization(true)
                .system(system)
                .build();
        system.addSpecificationGroup(group);

        SystemModel model = SystemModel.builder()
                .id(MODEL_ID)
                .name("1.0.0")
                .description("First revision")
                .version("1.0.0")
                .deprecated(false)
                .source(SystemModelSource.DISCOVERED)
                .build();
        group.addSystemModel(model);

        Operation operation = Operation.builder()
                .id("model-1-createPayment")
                .name("createPayment")
                .description("Create a payment")
                .method("POST")
                .path("/pay")
                .specification(yamlMapper.createObjectNode().put("protocol", "SOAP").put("binding", "PaymentBinding"))
                .build();
        operation.setSystemModel(model);
        model.addProvidedOperation(operation);

        SpecificationSource fallbackSource = SpecificationSource.builder()
                .id("source-main")
                .name(FALLBACK_SOURCE_NAME)
                .isMainSource(true)
                .source(FALLBACK_SOURCE_CONTENT)
                .build();
        fallbackSource.setSystemModel(model);
        model.addProvidedSpecificationSource(fallbackSource);
        fallbackSourceHash = fallbackSource.getSourceHash();

        SpecificationSource directSource = SpecificationSource.builder()
                .id("source-types")
                .name(DIRECT_SOURCE_NAME)
                .isMainSource(false)
                .source(DIRECT_SOURCE_CONTENT)
                .build();
        directSource.setSystemModel(model);
        model.addProvidedSpecificationSource(directSource);
        directSourceHash = directSource.getSourceHash();

        return system;
    }

    /**
     * Writes the exported YAML documents and their source files into {@code archiveDir}, mirroring
     * the export archive layout. The fallback source lands only under {@code resources/}; the direct
     * source lands at its recorded path.
     */
    private File writeArchive(IntegrationSystem system, Path archiveDir) throws Exception {
        ExportedIntegrationSystem exportedSystem = (ExportedIntegrationSystem) serializer.serialize(system);

        Path serviceFile = archiveDir.resolve(exportedSystem.getFileName());
        writeYaml(serviceFile, exportedSystem);

        for (ExportedSpecificationGroup exportedGroup : exportedSystem.getSpecificationGroups()) {
            Path groupFile = archiveDir.resolve(exportedGroup.getFileName());
            writeYaml(groupFile, exportedGroup);

            for (ExportedSpecification exportedSpecification : exportedGroup.getSpecifications()) {
                Path specFile = archiveDir.resolve(exportedSpecification.getFileName());
                writeYaml(specFile, exportedSpecification);

                for (ExportedSpecificationSource source : exportedSpecification.getSpecificationSources()) {
                    writeFile(archiveDir.resolve(source.getName()), source.getSource());
                }
            }
        }
        return serviceFile.toFile();
    }

    private void writeYaml(Path path, ExportedSystemObject exportedObject) throws Exception {
        writeFile(path, yamlMapper.writeValueAsString(exportedObject.getObjectNode()));
    }

    private static void writeFile(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static String fileNameOf(String recordedName) {
        return Path.of(recordedName).getFileName().toString();
    }

    private static SpecificationSource findSource(SystemModel model, String name) {
        SpecificationSource source = model.getSpecificationSources().stream()
                .filter(candidate -> name.equals(candidate.getName()))
                .findFirst()
                .orElse(null);
        assertNotNull(source, "Expected a specification source named " + name);
        return source;
    }
}
