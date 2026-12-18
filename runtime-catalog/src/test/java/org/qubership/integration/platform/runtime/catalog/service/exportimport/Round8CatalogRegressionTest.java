package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.codegen.SystemModelCodeGenerator;
import org.qubership.integration.platform.codegen.TargetProtocol;
import org.qubership.integration.platform.codegen.model.CodegenSystemModel;
import org.qubership.integration.platform.compiler.CompilerService;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.revert.V101RevertMigration;
import org.qubership.integration.platform.io.readers.migrations.system.ServiceFormatException;
import org.qubership.integration.platform.io.readers.migrations.system.V100ServiceImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.MigrationFieldInContentStrategy;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.MigrationFieldStrategy;
import org.qubership.integration.platform.io.readers.migrations.versions.strategies.VersionFieldStrategy;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser.MissingWsdlSourceException;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlVersionParser;
import org.qubership.integration.platform.runtime.catalog.configuration.ApplicationJsonSchemaProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedIntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelLabelsRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.IntegrationSystemDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SpecificationGroupDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemModelDtoMapper;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceSerializer;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Manifest;
import javax.xml.parsers.SAXParserFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Round8CatalogRegressionTest {

    @Test
    void f327LegacyExportRejectsApiSourceCollidingWithLegacyMetadataFilename() {
        ServiceSerializer serializer = buildSerializer(mock(OperationSchemaExtractor.class));

        IntegrationSystem collidingService = buildSystem("orders", "orders-http", "orders-http-1.0",
                OperationProtocol.HTTP, "service-orders.yaml", "openapi: 3.0.3\ninfo:\n  title: Orders\n  version: '1.0'\npaths: {}\n");
        ServiceFormatException serviceCollision = assertThrows(
                ServiceFormatException.class,
                () -> serializer.serialize(collidingService, null, true));
        assertTrue(serviceCollision.getMessage().contains("orders"));
        assertTrue(serviceCollision.getMessage().contains("orders-http"));
        assertTrue(serviceCollision.getMessage().contains("orders-http-1.0"));
        assertTrue(serviceCollision.getMessage().contains("service-orders.yaml"));

        IntegrationSystem collidingSpec = buildSystem("orders", "orders-http", "orders-http-1.0",
                OperationProtocol.HTTP, "specification-orders-http-1.0.yaml", "openapi: 3.0.3\ninfo:\n  title: Orders\n  version: '1.0'\npaths: {}\n");
        ServiceFormatException specCollision = assertThrows(
                ServiceFormatException.class,
                () -> serializer.serialize(collidingSpec, null, true));
        assertTrue(specCollision.getMessage().contains("specification-orders-http-1.0.yaml"));

        IntegrationSystem normal = buildSystem("orders", "orders-http", "orders-http-1.0",
                OperationProtocol.HTTP, "orders-contract.yaml", "openapi: 3.0.3\ninfo:\n  title: Orders\n  version: '1.0'\npaths: {}\n");
        serializer.serialize(normal, null, true);
    }

    @Test
    void legacyExportReservesOnlySelectedGroupNamesBeforeWritingSources() {
        ServiceSerializer serializer = buildSerializer(mock(OperationSchemaExtractor.class));
        IntegrationSystem system = buildSystem("orders", "http", "v1", OperationProtocol.HTTP, "orders.yaml",
                "openapi: 3.0.3\ninfo: {title: Orders, version: '1.0'}\npaths: {}\n");
        SpecificationGroup http = system.getSpecificationGroups().getFirst();
        SpecificationGroup empty = SpecificationGroup.builder().id("empty").name("empty").system(system).systemModels(List.of()).build();
        system.setSpecificationGroups(List.of(http, empty));

        ExportedIntegrationSystem all = (ExportedIntegrationSystem) serializer.serialize(system, null, true);
        assertEquals(List.of("http", "empty"), all.getSpecificationGroups().stream().map(ExportedSpecificationGroup::getId).toList());

        http.getSystemModels().getFirst().getSpecificationSources().getFirst().setArchiveFilePath("specGroup-empty.yaml");
        ExportedIntegrationSystem selected = (ExportedIntegrationSystem) serializer.serialize(system, Set.of("v1"), true);
        assertEquals(List.of("http"), selected.getSpecificationGroups().stream().map(ExportedSpecificationGroup::getId).toList());
        ServiceFormatException collision = assertThrows(ServiceFormatException.class, () -> serializer.serialize(system, null, true));
        assertTrue(collision.getMessage().contains("specGroup-empty.yaml"));
    }

    @ParameterizedTest
    @CsvSource({
        "source.input.wsdl, hello.wsdl, false",
        "hello.wsdl, request.xsd, false",
        "source.input.wsdl, hello.wsdl, true",
        "hello.wsdl, request.xsd, true"
    })
    void identifiesTheMissingWsdlDependencyOnce(String rootFile, String dependency, boolean hasBinding) throws Exception {
        URI rootUri = getClass().getResource("/conformance/wsdl-multifile-bindings/" + rootFile).toURI();
        WsdlSpecificationParser wsdl = new WsdlSpecificationParser(new WsdlVersionParser(SAXParserFactory.newDefaultInstance()));
        ServiceSerializer serializer = buildSerializer(new OperationSchemaExtractor(List.of(wsdl)));
        IntegrationSystem system = buildSoapSystemWithMissingBinding("orders", "orders-soap", "orders-soap-1.0");
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        if (hasBinding) {
            model.setApi(true);
            model.getOperations().getFirst().setSpecification(
                    com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                            .put("binding", "HelloSOAP").put("protocol", "SOAP"));
        }
        SpecificationSource source = model.getSpecificationSources().getFirst();
        source.setName(rootFile);
        source.setSource(Files.readString(Path.of(rootUri)));

        ServiceFormatException failure = assertThrows(ServiceFormatException.class, () -> serializer.serialize(system, null, false));

        assertEquals("Cannot export service orders, API group orders-soap, version orders-soap-1.0. "
                + "Missing WSDL source '" + dependency + "' referenced by '" + rootFile + "'. "
                + "Restore the source or correct its reference.", failure.getMessage());
    }

    @Test
    void f355WsdlExportTailorsRecoveryMessageByFailureCause() {
        OperationSchemaExtractor extractor = mock(OperationSchemaExtractor.class);
        ServiceSerializer serializer = buildSerializer(extractor);
        IntegrationSystem soapSystem = buildSoapSystemWithMissingBinding("orders", "orders-events", "orders-events-1.0.0");

        SpecificationSource root = soapSystem.getSpecificationGroups().getFirst().getSystemModels().getFirst()
                .getSpecificationSources().getFirst();
        root.setMainSource(false);
        doThrow(new SpecificationParserException("Couldn't determine main specification source"))
                .when(extractor).readHistoricalWsdlOperations(any(), any());
        ServiceFormatException unmarkedRoot = assertThrows(
                ServiceFormatException.class,
                () -> serializer.serialize(soapSystem, null, false));
        assertTrue(unmarkedRoot.getMessage().contains("No WSDL source is marked as the root"));
        assertTrue(unmarkedRoot.getMessage().contains("Mark the root source or export in the legacy format."));

        root.setMainSource(true);
        doThrow(new MissingWsdlSourceException("shipping.wsdl"))
                .when(extractor).readHistoricalWsdlOperations(any(), any());
        ServiceFormatException missingDep = assertThrows(
                ServiceFormatException.class,
                () -> serializer.serialize(soapSystem, null, false));
        assertTrue(missingDep.getMessage().contains("Referenced WSDL source 'shipping.wsdl' is missing"));
        assertTrue(missingDep.getMessage().contains("Restore the source or correct its reference in the importing WSDL or XSD."));

        doThrow(new SpecificationParserException("Unexpected EOF in XML prolog"))
                .when(extractor).readHistoricalWsdlOperations(any(), any());
        ServiceFormatException malformedXml = assertThrows(
                ServiceFormatException.class,
                () -> serializer.serialize(soapSystem, null, false));
        assertTrue(malformedXml.getMessage().contains("Unexpected EOF in XML prolog"));
        assertTrue(malformedXml.getMessage().contains("Fix the XML syntax in the WSDL source and retry the export."));
    }

    @Test
    void f328ComposedGraphqlSourceFallsBackToFirstMainSourceForHistoricalMultiMainModel() {
        SystemModelRepository repo = mock(SystemModelRepository.class);
        SystemModelBaseService service = new SystemModelBaseService(
                repo, List.of(), mock(CompilerService.class),
                mock(SystemModelLabelsRepository.class), mock(ActionsLogService.class));

        IntegrationSystem system = IntegrationSystem.builder().id("sys").protocol(OperationProtocol.GRAPHQL).build();
        SpecificationGroup group = SpecificationGroup.builder().id("grp").system(system).build();
        String rootSdl = "type Query { payment: String }";
        String companionSdl = "type Payment { id: ID! }";
        SystemModel historical = SystemModel.builder()
                .id("hist-1")
                .specificationGroup(group)
                .specificationSources(List.of(
                        SpecificationSource.builder().name("orders.graphql").source(rootSdl).isMainSource(true).build(),
                        SpecificationSource.builder().name("types.graphql").source(companionSdl).isMainSource(true).build()))
                .build();
        when(repo.findById("hist-1")).thenReturn(Optional.of(historical));

        assertEquals(rootSdl, service.getComposedSystemModelSource("hist-1"));

        SystemModel typed = SystemModel.builder()
                .id("typed-1")
                .specificationGroup(group)
                .specificationSources(List.of(
                        SpecificationSource.builder().name("orders.graphql").source(rootSdl).isMainSource(true).build(),
                        SpecificationSource.builder().name("types.graphql").source(companionSdl).isMainSource(false).build(),
                        SpecificationSource.builder().name("README.md").source("# Docs").isMainSource(false).build()))
                .build();
        when(repo.findById("typed-1")).thenReturn(Optional.of(typed));

        String composed = service.getComposedSystemModelSource("typed-1");
        assertTrue(composed.contains(rootSdl));
        assertTrue(composed.contains(companionSdl));
        assertFalse(composed.contains("# Docs"));
    }

    @Test
    void f357InvalidXmlEncodingReportsExactMemberPathAndEncoding() {
        SpecificationImportService importService = new SpecificationImportService(
                null, null, null, new ProtocolExtractionService(new ObjectMapper(), new YAMLMapper()),
                new ObjectMapper(), null, null, null, null, null);
        byte[] invalidUtf8 = concat("<?xml version=\"1.0\" encoding=\"UTF-8\"?><schema>".getBytes(StandardCharsets.UTF_8),
                new byte[] {(byte) 0xFF, (byte) 0xFE});
        MockMultipartFile badXsd = new MockMultipartFile("file", "types/order.xsd", "application/xml", invalidUtf8);

        SpecificationImportException error = assertThrows(
                SpecificationImportException.class,
                () -> ReflectionTestUtils.invokeMethod(importService, "getSpecificationSources",
                        OperationProtocol.SOAP, List.of(badXsd)));
        assertTrue(error.getMessage().contains("types/order.xsd"));
        assertTrue(error.getMessage().contains("UTF-8"));
    }

    @Test
    void f358NativeGrpcPrecompilationLogsGroupAndSourceInsteadOfNullModelId() {
        SystemModelCodeGenerator generator = new StubGrpcGenerator();
        SystemModelBaseService service = new SystemModelBaseService(
                mock(SystemModelRepository.class), List.of(generator), mock(CompilerService.class),
                mock(SystemModelLabelsRepository.class), mock(ActionsLogService.class));

        Logger logger = (Logger) LoggerFactory.getLogger(SystemModelBaseService.class);
        Level previousLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            List<SpecificationSource> sources = List.of(
                    SpecificationSource.builder().name("orders.proto").source("syntax = \"proto3\";").isMainSource(true).build());
            service.compileGrpcLibraryForUpload("orders-group", sources);
            List<String> uploadLogs = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertTrue(uploadLogs.stream().anyMatch(msg -> msg.contains("orders-group") && msg.contains("orders.proto")));
            assertTrue(uploadLogs.stream().noneMatch(msg -> msg.contains("id null")));

            appender.list.clear();
            service.compileGrpcLibrary("orders-v1", sources);
            List<String> archiveLogs = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertTrue(archiveLogs.stream().anyMatch(msg -> msg.contains("system model with id orders-v1")));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
        }
    }

    private ServiceSerializer buildSerializer(OperationSchemaExtractor schemaExtractor) {
        YAMLMapper yamlMapper = new MapperAutoConfiguration().yamlExportImportMapper(true);
        MigrationFieldStrategy migrationFieldStrategy = new MigrationFieldStrategy();
        VersionsGetterService versionsGetterService = new VersionsGetterService(List.of(
                migrationFieldStrategy,
                new MigrationFieldInContentStrategy(migrationFieldStrategy),
                new VersionFieldStrategy()));
        FileMigrationService migrationService = new FileMigrationService(
                yamlMapper, versionsGetterService, List.of(new V101RevertMigration()));
        return new ServiceSerializer(
                yamlMapper,
                new IntegrationSystemDtoMapper(new ApplicationJsonSchemaProperties(), List.of(new V100ServiceImportFileMigration())),
                new SpecificationGroupDtoMapper(new ApplicationJsonSchemaProperties()),
                new SystemModelDtoMapper(new ApplicationJsonSchemaProperties()),
                migrationService,
                schemaExtractor);
    }

    private static IntegrationSystem buildSystem(
            String systemId, String groupId, String modelId, OperationProtocol protocol, String sourceFileName, String sourceText
    ) {
        IntegrationSystem system = IntegrationSystem.builder()
                .id(systemId)
                .name(systemId)
                .integrationSystemType(IntegrationSystemType.EXTERNAL)
                .protocol(protocol)
                .build();
        SpecificationGroup group = SpecificationGroup.builder()
                .id(groupId)
                .name(groupId)
                .system(system)
                .build();
        SystemModel model = SystemModel.builder()
                .id(modelId)
                .name("1.0")
                .version("1.0")
                .specificationGroup(group)
                .build();
        SpecificationSource source = SpecificationSource.builder()
                .id("src-1")
                .name(sourceFileName)
                .archiveFilePath(sourceFileName)
                .isMainSource(true)
                .source(sourceText)
                .systemModel(model)
                .build();
        model.setSpecificationSources(List.of(source));
        model.setOperations(List.of());
        group.setSystemModels(List.of(model));
        system.setSpecificationGroups(List.of(group));
        return system;
    }

    private static IntegrationSystem buildSoapSystemWithMissingBinding(String systemId, String groupId, String modelId) {
        IntegrationSystem system = buildSystem(systemId, groupId, modelId,
                OperationProtocol.SOAP, "orders.wsdl", "<definitions/>");
        SystemModel model = system.getSpecificationGroups().getFirst().getSystemModels().getFirst();
        Operation op = Operation.builder()
                .id(modelId + "-GetOrder")
                .name("GetOrder")
                .method("POST")
                .path("")
                .systemModel(model)
                .build();
        model.setOperations(List.of(op));
        return system;
    }

    @TargetProtocol(protocol = org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol.GRPC)
    private static final class StubGrpcGenerator implements SystemModelCodeGenerator {
        @Override
        public Map<String, String> generateCode(CodegenSystemModel model) {
            return Map.of();
        }

        @Override
        public Manifest generateManifest(CodegenSystemModel model) {
            return new Manifest();
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
