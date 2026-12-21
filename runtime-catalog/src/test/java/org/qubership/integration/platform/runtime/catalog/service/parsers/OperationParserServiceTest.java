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

package org.qubership.integration.platform.runtime.catalog.service.parsers;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.impl.ProtobufSpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedEnvironmentImpl;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarVersionException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SystemModelLibraryGenerationException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.CompiledLibrary;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SpecificationGroupRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.EnvironmentBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.ImportedOperationIds;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers {@link OperationParserService#parse} branches that the identity test does not: the missing
 * parser and parser-error translation, the per-protocol environment dispatch, generated versioning,
 * and operation-id de-duplication. The identity test owns the persistence invariant and the two duplicate
 * checks.
 */
@ExtendWith(MockitoExtension.class)
class OperationParserServiceTest {

    private static final String GROUP_ID = "group-1";
    private static final String DECLARED_VERSION = "1.0.0";

    @Mock
    private EntityManager entityManager;
    @Mock
    private SystemModelRepository systemModelRepository;
    @Mock
    private OperationRepository operationRepository;
    @Mock
    private SpecificationGroupRepository specificationGroupRepository;
    @Mock
    private SystemModelBaseService systemModelBaseService;
    @Mock
    private ActionsLogService actionLogger;
    @Mock
    private EnvironmentBaseService environmentBaseService;

    private final TransactionHandler transactionHandler = new TransactionHandler();
    private final List<String> messages = new ArrayList<>();

    private SpecificationGroup specificationGroup;
    private IntegrationSystem system;

    @BeforeEach
    void setUp() {
        system = IntegrationSystem.builder().id("system-1").protocol(OperationProtocol.AMQP).build();
        specificationGroup = SpecificationGroup.builder().id(GROUP_ID).build();
        specificationGroup.setName("orders");
        specificationGroup.setSystem(system);
    }

    private OperationParserService serviceWith(SpecificationParser... parsers) {
        return new OperationParserService(
                new OperationSchemaExtractor(List.of(parsers)),
                entityManager,
                systemModelRepository,
                new ImportedOperationIds(operationRepository),
                specificationGroupRepository,
                systemModelBaseService,
                actionLogger,
                transactionHandler,
                environmentBaseService);
    }

    private void stubHappyPersistence() {
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID)).thenReturn(List.of());
    }

    private SystemModel parse(SpecificationParser parser, String parserName) throws Exception {
        return serviceWith(parser).parse(parserName, GROUP_ID, List.of(), null, Set.of(), messages::add).get();
    }

    @Test
    void parseFailsWhenNoParserIsRegisteredForTheProtocol() {
        OperationParserService service = serviceWith(new SwaggerParser(ParsedSystemModelImpl.builder().build()));

        CompletableFuture<SystemModel> result =
                service.parse("unknown", GROUP_ID, List.of(), null, Set.of(), messages::add);

        assertThatThrownBy(result::get)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("No specification parser is registered for protocol 'unknown'");
        assertThat(specificationGroup.getSystemModels()).isEmpty();
    }

    @Test
    void parseTranslatesLibraryParserExceptionToImportException() {
        OperationParserService service =
                serviceWith(new SwaggerParser(new SpecificationParserException("malformed schema")));

        CompletableFuture<SystemModel> result =
                service.parse("swagger", GROUP_ID, List.of(), null, Set.of(), messages::add);

        assertThatThrownBy(result::get)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContaining("malformed schema");
    }

    @Test
    void parseDispatchesSwaggerEnvironmentsToTheSwaggerResolver() throws Exception {
        stubHappyPersistence();
        parse(new SwaggerParser(modelWithOneEnvironment()), "swagger");

        verify(environmentBaseService).resolveSwaggerEnvironments(any(), eq(specificationGroup));
        verify(environmentBaseService, never()).resolveWsdlEnvironments(any(), any(), any());
        verify(environmentBaseService, never()).resolveEnvironments(any(), any(), any(), any());
    }

    @Test
    void parseDispatchesSoapEnvironmentsToTheWsdlResolver() throws Exception {
        stubHappyPersistence();
        parse(new SoapParser(modelWithOneEnvironment()), "soap");

        verify(environmentBaseService).resolveWsdlEnvironments(any(), eq(system), any());
        verify(environmentBaseService, never()).resolveSwaggerEnvironments(any(), any());
        verify(environmentBaseService, never()).resolveEnvironments(any(), any(), any(), any());
    }

    @Test
    void parseDispatchesAsyncapiEnvironmentsToTheSharedResolver() throws Exception {
        stubHappyPersistence();
        parse(new AsyncapiParser(modelWithOneEnvironment()), "asyncapi");

        verify(environmentBaseService).resolveEnvironments(any(), eq(system), eq(OperationProtocol.AMQP), any());
        verify(environmentBaseService, never()).resolveSwaggerEnvironments(any(), any());
        verify(environmentBaseService, never()).resolveWsdlEnvironments(any(), any(), any());
    }

    @Test
    void parseReconcilesNoEnvironmentsForGraphqlAndGrpc() throws Exception {
        stubHappyPersistence();
        parse(new SchemaParser(modelWithOneEnvironment()), "graphqlschema");

        verify(environmentBaseService, never()).resolveSwaggerEnvironments(any(), any());
        verify(environmentBaseService, never()).resolveWsdlEnvironments(any(), any(), any());
        verify(environmentBaseService, never()).resolveEnvironments(any(), any(), any(), any());
    }

    @Test
    void parseGeneratesSequentialVersionWhenNoneIsDeclared() throws Exception {
        stubHappyPersistence();
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of(SystemModel.builder().build(), SystemModel.builder().build()));

        SystemModel result = parse(new SchemaParser(ParsedSystemModelImpl.builder().version(null).build()), "graphqlschema");

        assertThat(result.getVersion()).isEqualTo("3.0.0");
        assertThat(result.getName()).isEqualTo("3.0.0");
    }

    @ParameterizedTest
    @CsvSource({"2.0.0, 3.0.0", "1.0.0 3.0.0, 4.0.0"})
    void parseSkipsAnOccupiedAutomaticVersion(String existing, String expectedVersion) throws Exception {
        stubHappyPersistence();
        List<SystemModel> models = Arrays.stream(existing.split(" "))
                .<SystemModel>map(version -> SystemModel.builder().version(version).build()).toList();
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID)).thenReturn(models);

        SystemModel result = parse(new SchemaParser(ParsedSystemModelImpl.builder().build()), "graphqlschema");

        assertThat(result.getVersion()).isEqualTo(expectedVersion);
    }

    @ParameterizedTest
    @CsvSource({"catalog.graphql, 1.0.0", "catalog-v2.4.1.graphql, 2.4.1"})
    void sourceUploadUsesTheFileVersionOrTheDefault(String fileName, String expectedVersion) throws Exception {
        stubHappyPersistence();
        system.setProtocol(OperationProtocol.GRAPHQL);
        List<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources =
                List.of(org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource
                        .builder().name(fileName).isMainSource(true).build());
        OperationParserService service = serviceWith(new SchemaParser(ParsedSystemModelImpl.builder().build()));

        SystemModel result = service.parse("graphqlschema", GROUP_ID, sources, OperationProtocol.GRAPHQL, Set.of(), messages::add).get();

        assertThat(result.getVersion()).isEqualTo(expectedVersion);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void protobufUploadGetsItsVersionFromTheRpcSource(boolean dependencyFirst) throws Exception {
        stubHappyPersistence();
        system.setProtocol(OperationProtocol.GRPC);
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource messagesSource = protoSource("messages-v9.0.0.proto", """
                syntax = "proto3";
                package orders;
                message PlaceRequest { string id = 1; }
                message PlaceResponse { bool accepted = 1; }
                """);
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource serviceSource = protoSource("orders-v2.3.4.proto", """
                syntax = "proto3";
                package orders;
                import "messages-v9.0.0.proto";
                service Orders { rpc Place (PlaceRequest) returns (PlaceResponse); }
                """);
        List<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources = dependencyFirst ? List.of(messagesSource, serviceSource) : List.of(serviceSource, messagesSource);

        OperationParserService service = serviceWith(new ProtobufSpecificationParser(new ObjectMapper()));
        SystemModel result = service.parse("protobuf", GROUP_ID, sources, OperationProtocol.GRPC, Set.of(), messages::add).get();

        assertThat(result.getVersion()).isEqualTo("2.3.4");
        assertThat(result.getOperations()).extracting(Operation::getName).containsExactly("Orders.Place");
        assertThat(serviceSource.isMainSource()).isTrue();
        assertThat(messagesSource.isMainSource()).isFalse();
        assertThat(result.getSpecificationSources()).containsExactlyElementsOf(sources);
    }

    @Test
    void protobufUploadRetainsOperationsFromEveryServiceSource() throws Exception {
        stubHappyPersistence();
        system.setProtocol(OperationProtocol.GRPC);
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource ordersSource = protoSource("orders-v2.0.0.proto", """
                syntax = "proto3";
                package orders;
                message Order {}
                service Orders { rpc Get (Order) returns (Order); }
                """);
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource stocksSource = protoSource("stocks-v6.0.0.proto", """
                syntax = "proto3";
                package stocks;
                message Stock {}
                service Stocks { rpc Get (Stock) returns (Stock); }
                """);
        ordersSource.setMainSource(false);
        stocksSource.setMainSource(false);
        List<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources = List.of(stocksSource, ordersSource);

        OperationParserService service = serviceWith(new ProtobufSpecificationParser(new ObjectMapper()));
        SystemModel result = service.parse("protobuf", GROUP_ID, sources, OperationProtocol.GRPC, Set.of(), messages::add).get();

        assertThat(result.getVersion()).isEqualTo("2.0.0");
        assertThat(result.getOperations()).extracting(Operation::getName)
                .containsExactlyInAnyOrder("Orders.Get", "Stocks.Get");
        assertThat(ordersSource.isMainSource()).isTrue();
        assertThat(stocksSource.isMainSource()).isFalse();
        assertThat(result.getSpecificationSources()).containsExactlyElementsOf(sources);
    }

    private static org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource
            protoSource(String name, String content) {
        return org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource.builder()
                .name(name).source(content).isMainSource(true).build();
    }

    @Test
    void parseGivesDuplicateOperationNamesDistinctIdsAndReportsThem() throws Exception {
        stubHappyPersistence();
        ParsedSystemModel model = ParsedSystemModelImpl.builder()
                .version(DECLARED_VERSION)
                .operations(new ArrayList<>(List.of(
                        ParsedOperationImpl.builder().name("getPet").build(),
                        ParsedOperationImpl.builder().name("getPet").build())))
                .build();

        SystemModel result = parse(new SchemaParser(model), "graphqlschema");

        List<String> operationIds = result.getOperations().stream().map(Operation::getId).toList();
        String base = GROUP_ID + "-" + DECLARED_VERSION + "-getPet";
        assertThat(operationIds).containsExactly(base, base + "-1");
        assertThat(messages).anyMatch(message -> message.contains("Duplicated operation identifier: getPet"));
    }

    @Test
    void firstNativeUploadStoresItsProtocolWithTheCompiledLibrary() throws Exception {
        stubHappyPersistence();
        system.setProtocol(null);
        doAnswer(invocation -> {
            SystemModel model = invocation.getArgument(0);
            assertThat(model.getSpecificationGroup().getSystem().getProtocol()).isEqualTo(OperationProtocol.GRAPHQL);
            CompiledLibrary library = new CompiledLibrary();
            library.setName("orders.jar");
            model.setCompiledLibrary(library);
            return null;
        }).when(systemModelBaseService).patchModelWithCompiledLibrary(any());
        OperationParserService service = serviceWith(new SchemaParser(
                ParsedSystemModelImpl.builder().version(DECLARED_VERSION).build()));

        SystemModel result = service.parse("graphqlschema", GROUP_ID, List.of(), OperationProtocol.GRAPHQL,
                Set.of(), messages::add).get();

        assertThat(system.getProtocol()).isEqualTo(OperationProtocol.GRAPHQL);
        assertThat(result.getCompiledLibrary()).extracting(CompiledLibrary::getName).isEqualTo("orders.jar");
        verify(entityManager).persist(result);
    }

    @Test
    void compilesGrpcLibraryBeforeLockingTheGroup() throws Exception {
        stubHappyPersistence();
        system.setProtocol(null);
        byte[] library = new byte[] {1, 2, 3};
        List<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources = List.of(protoSource("orders-v2.3.4.proto", """
                syntax = "proto3";
                message Order { string id = 1; }
                service Orders { rpc Read (Order) returns (Order); }
                """));
        when(systemModelBaseService.compileGrpcLibraryForUpload(GROUP_ID, sources)).thenReturn(library);
        OperationParserService service = serviceWith(new ProtobufSpecificationParser(new ObjectMapper()));

        SystemModel result = service.parse("protobuf", GROUP_ID, sources, OperationProtocol.GRPC,
                Set.of(), messages::add).get();

        InOrder order = inOrder(systemModelBaseService, specificationGroupRepository, entityManager);
        order.verify(systemModelBaseService).compileGrpcLibraryForUpload(GROUP_ID, sources);
        order.verify(specificationGroupRepository).findByIdForUpdate(GROUP_ID);
        order.verify(systemModelBaseService).attachCompiledLibrary(result, library);
        order.verify(entityManager).persist(result);
    }

    @Test
    void rejectsAnExplicitDuplicateGrpcVersionBeforeCompiling() {
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of(SystemModel.builder().version("2.3.4").build()));
        List<org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource> sources = List.of(protoSource("orders-v2.3.4.proto", """
                syntax = "proto3";
                message Order { string id = 1; }
                service Orders { rpc Read (Order) returns (Order); }
                """));
        OperationParserService parser = serviceWith(new ProtobufSpecificationParser(new ObjectMapper()));

        CompletableFuture<SystemModel> upload = parser.parse("protobuf", GROUP_ID, sources, OperationProtocol.GRPC, Set.of(), messages::add);

        assertThatThrownBy(upload::get).hasCauseInstanceOf(SpecificationSimilarVersionException.class);
        verify(systemModelBaseService, never()).compileGrpcLibraryForUpload(any(), any());
        verify(entityManager, never()).persist(any());
    }

    @Test
    void nativeUploadWithACompilationFailureDoesNotInsertTheApi() {
        stubHappyPersistence();
        system.setProtocol(null);
        doThrow(new SystemModelLibraryGenerationException("Failed to compile code.", new IllegalStateException("javac")))
                .when(systemModelBaseService).patchModelWithCompiledLibrary(any());
        OperationParserService service = serviceWith(new SchemaParser(
                ParsedSystemModelImpl.builder().version(DECLARED_VERSION).build()));

        CompletableFuture<SystemModel> result = service.parse("graphqlschema", GROUP_ID, List.of(), OperationProtocol.GRAPHQL,
                Set.of(), messages::add);

        assertThatThrownBy(result::get)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(SystemModelLibraryGenerationException.class)
                .hasMessage("Failed to compile code.");
        assertThat(specificationGroup.getSystemModels()).isEmpty();
        verify(entityManager, never()).persist(any(SystemModel.class));
    }

    @Test
    void nativeUploadRejectsAProtocolSetByAnotherImport() {
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        system.setProtocol(null);
        doAnswer(invocation -> {
            system.setProtocol(OperationProtocol.HTTP);
            return null;
        }).when(entityManager).refresh(system);
        OperationParserService service = serviceWith(new SchemaParser(
                ParsedSystemModelImpl.builder().version(DECLARED_VERSION).build()));

        CompletableFuture<SystemModel> result = service.parse("graphqlschema", GROUP_ID, List.of(), OperationProtocol.GRAPHQL,
                Set.of(), messages::add);

        assertThatThrownBy(result::get)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage("Service system-1 uses HTTP. These files use GRAPHQL. "
                        + "Upload an HTTP definition or select a service that uses GRAPHQL.");
        assertThat(system.getProtocol()).isEqualTo(OperationProtocol.HTTP);
        assertThat(specificationGroup.getSystemModels()).isEmpty();
    }

    @Test
    void nativeUploadLocksAndRefreshesPreconfiguredProtocol() {
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        system.setProtocol(OperationProtocol.HTTP);
        doAnswer(invocation -> {
            system.setProtocol(OperationProtocol.SOAP);
            return null;
        }).when(entityManager).refresh(system);
        OperationParserService service = serviceWith(new SwaggerParser(
                ParsedSystemModelImpl.builder().version(DECLARED_VERSION).build()));

        CompletableFuture<SystemModel> result = service.parse("swagger", GROUP_ID, List.of(), OperationProtocol.HTTP,
                Set.of(), messages::add);

        assertThatThrownBy(result::get)
                .isInstanceOf(ExecutionException.class)
                .cause()
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage("Service system-1 uses SOAP. These files use HTTP. "
                        + "Upload a SOAP definition or select a service that uses HTTP.");
        verify(entityManager).lock(system, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        verify(entityManager).refresh(system);
        assertThat(specificationGroup.getSystemModels()).isEmpty();
    }

    @Test
    void parseAutoVersionSkipsHistoricalModelNameWhenVersionIsBlank() throws Exception {
        SystemModel existing = SystemModel.builder().id("legacy-1").version("1.0.0").build();
        SystemModel historical = SystemModel.builder().id("legacy-2").version("   ").build();
        historical.setName("2.0.0");
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of(existing, historical));

        SystemModel created = parse(new SwaggerParser(ParsedSystemModelImpl.builder().build()), "swagger");

        assertThat(created.getVersion()).isEqualTo("3.0.0");
        assertThat(created.getName()).isEqualTo("3.0.0");
    }

    private static ParsedSystemModel modelWithOneEnvironment() {
        return ParsedSystemModelImpl.builder()
                .version(DECLARED_VERSION)
                .environments(new ArrayList<>(List.of(
                        ParsedEnvironmentImpl.builder().name("prod").address("http://prod").build())))
                .build();
    }

    /**
     * Base for the protocol-specific stub parsers. The {@code @Parser} protocol lives on each
     * subclass because {@code OperationParserService} keys the parsers by the annotation on their
     * concrete class; the returned model (or the failure to raise) is passed per instance.
     */
    private abstract static class StubParser implements SpecificationParser {
        private final ParsedSystemModel model;
        private final RuntimeException failure;

        StubParser(ParsedSystemModel model, RuntimeException failure) {
            this.model = model;
            this.failure = failure;
        }

        @Override
        public ParsedSystemModel parseSpecification(String groupId,
                                                    Collection<SpecificationSource> sources,
                                                    Consumer<String> messageHandler) {
            if (failure != null) {
                throw failure;
            }
            return model;
        }
    }

    @Parser("swagger")
    private static final class SwaggerParser extends StubParser {
        SwaggerParser(ParsedSystemModel model) {
            super(model, null);
        }

        SwaggerParser(RuntimeException failure) {
            super(null, failure);
        }
    }

    @Parser("soap")
    private static final class SoapParser extends StubParser {
        SoapParser(ParsedSystemModel model) {
            super(model, null);
        }
    }

    @Parser("asyncapi")
    private static final class AsyncapiParser extends StubParser {
        AsyncapiParser(ParsedSystemModel model) {
            super(model, null);
        }
    }

    @Parser("graphqlschema")
    private static final class SchemaParser extends StubParser {
        SchemaParser(ParsedSystemModel model) {
            super(model, null);
        }
    }
}
