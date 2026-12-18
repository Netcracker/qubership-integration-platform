package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarVersionException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SystemModelLibraryGenerationException;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.ConfigParameter;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SpecificationGroupRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.ConfigParameterService;
import org.qubership.integration.platform.runtime.catalog.service.SpecificationGroupService;
import org.qubership.integration.platform.runtime.catalog.service.SystemBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemService;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationParserService;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static java.util.Collections.emptySet;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.DIFFERENT_PROTOCOL_ERROR_MESSAGE;

/**
 * A specification import runs asynchronously, so the stored status is the only place its failure is
 * reported. These tests pin what a failure leaves behind: the status stays readable, the group the
 * import created is removed, and a rollback that fails cannot take the place of the real cause.
 */
@ExtendWith(MockitoExtension.class)
class SpecificationImportServiceTest {

    private static final String IMPORT_ID = "import-1";
    private static final String GROUP_ID = "system-1-group";

    @Mock
    private OperationParserService operationParserService;
    @Mock
    private SpecificationGroupRepository specificationGroupRepository;
    @Mock
    private ConfigParameterService configParameterService;
    @Mock
    private ProtocolExtractionService protocolExtractionService;
    @Mock
    private SystemBaseService systemBaseService;
    @Mock
    private SystemModelBaseService systemModelService;
    @Mock
    private SpecificationGroupService specificationGroupService;
    @Mock
    private EntityManager entityManager;
    @Mock
    private ActionsLogService actionLogger;
    @Mock
    private SystemService systemService;

    private final TransactionHandler transactionHandler = new TransactionHandler();

    private SpecificationImportService importService;

    @BeforeEach
    void setUp() {
        importService = new SpecificationImportService(operationParserService, specificationGroupRepository,
                configParameterService, protocolExtractionService,
                new ObjectMapper(), systemBaseService, systemModelService, specificationGroupService,
                transactionHandler, null);
    }

    private MultipartFile[] specificationFiles() {
        return new MultipartFile[]{
                new MockMultipartFile("files", "api.json", "application/json", "{}".getBytes())};
    }

    private void givenGroup(OperationProtocol protocol) {
        IntegrationSystem system = new IntegrationSystem();
        system.setId("system-1");
        system.setProtocol(protocol);
        SpecificationGroup group = new SpecificationGroup();
        group.setId(GROUP_ID);
        group.setSystem(system);
        when(specificationGroupRepository.getReferenceById(GROUP_ID)).thenReturn(group);
        when(protocolExtractionService.getOperationProtocol(any())).thenReturn(protocol);
    }

    private void givenUploadFails(Throwable failure) {
        when(operationParserService.parse(anyString(), anyString(), any(), any(), anySet(), any()))
                .thenReturn(CompletableFuture.failedFuture(failure));
    }

    private String storedStatus() {
        ArgumentCaptor<ConfigParameter> captor = ArgumentCaptor.forClass(ConfigParameter.class);
        verify(configParameterService, atLeastOnce()).update(captor.capture());
        return captor.getValue().getString();
    }

    private void givenStatus(String json) {
        ConfigParameter parameter = new ConfigParameter(
                SpecificationImportService.SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, IMPORT_ID);
        parameter.setString(json);
        when(configParameterService.findByName(
                SpecificationImportService.SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, IMPORT_ID))
                .thenReturn(parameter);
    }

    @Test
    void reportsTheByteOrderAndDeclarationWhenTheyDisagree() {
        givenGroup(OperationProtocol.SOAP);
        byte[] wsdl = "\uFEFF<?xml version='1.0' encoding='UTF-16BE'?><definitions/>"
                .getBytes(StandardCharsets.UTF_16LE);
        MultipartFile[] files = {new MockMultipartFile("files", "orders.wsdl", "text/xml", wsdl)};

        assertThatThrownBy(() -> importService.importSpecification(GROUP_ID, files))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessageContainingAll("orders.wsdl", "UTF-16LE byte order mark", "UTF-16BE");
    }

    @ParameterizedTest
    @CsvSource({
        "Invalid GraphQL SDL, Invalid GraphQL SDL, Invalid GraphQL SDL",
        "Cannot parse the API., Missing required source, Cannot parse the API. Missing required source"
    })
    void pollingReportsEachParserDiagnosticOnce(String message, String detail, String expected) {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new SpecificationImportException(message, new SpecificationParserException(detail)));

        importService.importSpecification(GROUP_ID, specificationFiles());
        givenStatus(storedStatus());

        assertThatThrownBy(() -> importService.importSessionIsDone(IMPORT_ID))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage(expected);
    }

    @Test
    @DisplayName("a failed import reports the same cause on every poll")
    void aFailedImportReportsTheSameCauseOnEveryPoll() {
        givenStatus("{\"importIsDone\":true,\"errorMessage\":\"protoc is missing\",\"business\":false}");

        for (int poll = 0; poll < 3; poll++) {
            assertThatThrownBy(() -> importService.importSessionIsDone(IMPORT_ID))
                    .isInstanceOf(SpecificationImportException.class)
                    .hasMessage("protoc is missing");
        }

        verify(configParameterService, never()).deleteByName(anyString(), anyString());
    }

    @Test
    @DisplayName("a finished import drops its status once it has been read")
    void aFinishedImportDropsItsStatusOnceItHasBeenRead() {
        givenStatus("{\"importIsDone\":true,\"business\":false}");

        assertThat(importService.importSessionIsDone(IMPORT_ID)).isTrue();

        verify(configParameterService).deleteByName(
                SpecificationImportService.SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, IMPORT_ID);
    }

    @Test
    @DisplayName("a failed import removes the specification group it created itself")
    void aFailedImportRemovesTheSpecificationGroupItCreatedItself() {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new IllegalStateException("parser blew up"));

        importService.importSpecification(GROUP_ID, specificationFiles(), true);

        verify(specificationGroupService).deleteEmptyImportGroup(GROUP_ID);
        assertThat(storedStatus()).contains("parser blew up");
    }

    @Test
    @DisplayName("an import into an existing group leaves that group alone")
    void anImportIntoAnExistingGroupLeavesThatGroupAlone() {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new IllegalStateException("parser blew up"));

        importService.importSpecification(GROUP_ID, specificationFiles());

        verify(specificationGroupService, never()).deleteEmptyImportGroup(anyString());
        assertThat(storedStatus()).contains("parser blew up");
    }

    @Test
    @DisplayName("a group that cannot be removed does not replace the reported cause")
    void aGroupThatCannotBeRemovedDoesNotReplaceTheReportedCause() {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new IllegalStateException("parser blew up"));
        doThrow(new IllegalStateException("group is still referenced"))
                .when(specificationGroupService).deleteEmptyImportGroup(GROUP_ID);

        importService.importSpecification(GROUP_ID, specificationFiles(), true);

        assertThat(storedStatus())
                .contains("parser blew up")
                .doesNotContain("group is still referenced");
    }

    @Test
    @DisplayName("a re-imported version is recorded as a rejection, not a failure")
    void aReImportedVersionIsRecordedAsARejection() {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new SpecificationSimilarVersionException("1.0.0"));

        importService.importSpecification(GROUP_ID, specificationFiles(), true);

        verify(specificationGroupService, never()).deleteEmptyImportGroup(anyString());
        assertThat(storedStatus())
                .contains("1.0.0")
                .contains("\"business\":true");
    }

    @Test
    void aNativeCompilationFailureReportsTheCompilerCause() {
        givenGroup(OperationProtocol.HTTP);
        givenUploadFails(new SystemModelLibraryGenerationException(
                "Failed to compile code.", new IllegalStateException("javac")));

        importService.importSpecification(GROUP_ID, specificationFiles(), true);

        verify(specificationGroupService).deleteEmptyImportGroup(GROUP_ID);
        assertThat(storedStatus()).contains("Failed to compile code. javac");
    }

    @Test
    void aRejectedFirstUploadAllowsAnUploadInAnotherProtocol() {
        IntegrationSystem system = IntegrationSystem.builder().id("system-1")
                .integrationSystemType(IntegrationSystemType.EXTERNAL).build();
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(system);
        when(entityManager.getReference(IntegrationSystem.class, "system-1")).thenReturn(system);
        when(operationParserService.parse(eq("graphqlschema"), eq("system-1-broken"), any(),
                eq(OperationProtocol.GRAPHQL), anySet(), any()))
                .thenReturn(CompletableFuture.failedFuture(new SpecificationImportException("Invalid GraphQL")));
        when(operationParserService.parse(eq("swagger"), eq("system-1-orders"), any(),
                eq(OperationProtocol.HTTP), anySet(), any()))
                .thenReturn(CompletableFuture.completedFuture(new SystemModel()));
        ObjectMapper mapper = new ObjectMapper();
        ProtocolExtractionService protocolExtractor = new ProtocolExtractionService(mapper, null);
        SpecificationGroupService groups = groupsWith(protocolExtractor);
        SpecificationImportService uploads = new SpecificationImportService(operationParserService,
                specificationGroupRepository, configParameterService, protocolExtractor, mapper,
                systemBaseService, systemModelService, groups, transactionHandler, null);

        uploads.importSpecificationGroup("system-1", "broken", null, new MultipartFile[]{
                new MockMultipartFile("files", "broken.graphql", "text/plain", "type Query {".getBytes())});
        SpecificationImportService.GroupImport retry = uploads.importSpecificationGroup("system-1", "orders", null, new MultipartFile[]{
                new MockMultipartFile("files", "orders.json", "application/json", """
                        {"openapi":"3.0.3","info":{"title":"Orders","version":"1.0.0"},"paths":{}}
                        """.getBytes())});

        assertThat(retry.groupId()).isEqualTo("system-1-orders");
        assertThat(storedStatus()).contains("\"importIsDone\":true", "\"errorMessage\":null");
    }

    @Test
    void anExplicitProtocolRejectsAnUploadInAnotherProtocol() {
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(new IntegrationSystem("system-1"));
        when(protocolExtractionService.getOperationProtocol(any())).thenReturn(OperationProtocol.HTTP);

        MultipartFile[] files = specificationFiles();
        assertThatThrownBy(() -> importService.importSpecificationGroup(
                "system-1", "orders", "graphql", files))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage(DIFFERENT_PROTOCOL_ERROR_MESSAGE);
        verify(specificationGroupService, never()).createImportGroup(any(), anyString());
    }

    @Test
    void failedUploadCleanupKeepsAGroupWithAConcurrentSuccessfulUpload() {
        SpecificationGroup group = SpecificationGroup.builder().id(GROUP_ID).build();
        SystemModel successfulModel = SystemModel.builder().id("orders-1.0.0").build();
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(group));
        doAnswer(invocation -> {
            group.addSystemModel(successfulModel);
            return null;
        }).when(entityManager).refresh(group);

        groupsWith(protocolExtractionService).deleteEmptyImportGroup(GROUP_ID);

        assertThat(group.getSystemModels()).containsExactly(successfulModel);
        verify(specificationGroupRepository, never()).delete(group);
    }

    private SpecificationGroupService groupsWith(ProtocolExtractionService protocolExtractor) {
        return new SpecificationGroupService(specificationGroupRepository, actionLogger, systemService,
                protocolExtractor, null, null, entityManager);
    }

    @Test
    @DisplayName("a rollback that fails does not replace the reported cause")
    void aRollbackThatFailsDoesNotReplaceTheReportedCause() {
        SystemModel model = new SystemModel();
        model.setId("system-1-group-1.0.0");
        when(operationParserService.parse(anyString(), anyString(), any(), any(), anySet(), any()))
                .thenReturn(CompletableFuture.completedFuture(model));
        doThrow(new SystemModelLibraryGenerationException("Failed to compile code.", new IllegalStateException("javac")))
                .when(systemModelService).patchModelWithCompiledLibrary(model);
        doThrow(new IllegalStateException("delete failed")).when(systemModelService).delete(model);

        CompletableFuture<SystemModel> future = importService.importSimpleSpecification(
                "api.json", GROUP_ID, "http", "{}", emptySet(), message -> { });

        assertThatThrownBy(future::join)
                .hasRootCauseMessage("Failed to compile code.")
                .satisfies(thrown -> assertThat(thrown.getCause().getSuppressed())
                        .as("the rollback failure is suppressed, not reported in its place")
                        .extracting(Throwable::getMessage)
                        .containsExactly("delete failed"));
        verify(systemModelService).delete(model);
    }

    @Test
    void rejectsMultipleGraphqlRootFilesInSingleUpload() {
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(new IntegrationSystem("system-1"));
        ObjectMapper mapper = new ObjectMapper();
        ProtocolExtractionService protocolExtractor = new ProtocolExtractionService(mapper, null);
        SpecificationGroupService groups = groupsWith(protocolExtractor);
        SpecificationImportService uploads = new SpecificationImportService(operationParserService,
                specificationGroupRepository, configParameterService, protocolExtractor, mapper,
                systemBaseService, systemModelService, groups, transactionHandler, null);
        MultipartFile[] files = new MultipartFile[]{
                new MockMultipartFile("files", "first.graphql", "text/plain", "type Query { payment: String }".getBytes()),
                new MockMultipartFile("files", "second.graphql", "text/plain", "type Query { refund: String }".getBytes())
        };

        assertThatThrownBy(() -> uploads.importSpecificationGroup("system-1", "billing", null, files))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage("The upload contains more than one GraphQL schema root (first.graphql, second.graphql). "
                        + "Upload each schema and its source files separately.");
    }

    @Test
    void acceptsSplitGraphqlUploadWithSingleRootAndCompanionExtensions() {
        IntegrationSystem system = IntegrationSystem.builder().id("system-1")
                .integrationSystemType(IntegrationSystemType.EXTERNAL).build();
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(system);
        when(entityManager.getReference(IntegrationSystem.class, "system-1")).thenReturn(system);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<SpecificationSource>> sourcesCaptor = ArgumentCaptor.forClass(Collection.class);
        when(operationParserService.parse(eq("graphqlschema"), eq("system-1-billing"), sourcesCaptor.capture(),
                eq(OperationProtocol.GRAPHQL), anySet(), any()))
                .thenReturn(CompletableFuture.completedFuture(new SystemModel()));
        ObjectMapper mapper = new ObjectMapper();
        ProtocolExtractionService protocolExtractor = new ProtocolExtractionService(mapper, null);
        SpecificationGroupService groups = groupsWith(protocolExtractor);
        SpecificationImportService uploads = new SpecificationImportService(operationParserService,
                specificationGroupRepository, configParameterService, protocolExtractor, mapper,
                systemBaseService, systemModelService, groups, transactionHandler, null);
        MultipartFile[] files = new MultipartFile[]{
                new MockMultipartFile("files", "payments.graphql", "text/plain",
                        "type Payment { id: ID! }\nextend type Query { refunds: [Payment!]! }".getBytes()),
                new MockMultipartFile("files", "root.graphql", "text/plain",
                        "type Query { payment: Payment }".getBytes())
        };

        SpecificationImportService.GroupImport result = uploads.importSpecificationGroup("system-1", "billing", null, files);

        assertThat(result.groupId()).isEqualTo("system-1-billing");
        assertThat(sourcesCaptor.getValue())
                .extracting(SpecificationSource::getName, SpecificationSource::isMainSource)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("root.graphql", true),
                        org.assertj.core.groups.Tuple.tuple("payments.graphql", false));
    }

    @Test
    void acceptsSplitGraphqlUploadWithScalarRootAndGraphqlsExtension() {
        IntegrationSystem system = IntegrationSystem.builder().id("system-1")
                .integrationSystemType(IntegrationSystemType.EXTERNAL).build();
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(system);
        when(entityManager.getReference(IntegrationSystem.class, "system-1")).thenReturn(system);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<SpecificationSource>> sourcesCaptor = ArgumentCaptor.forClass(Collection.class);
        when(operationParserService.parse(eq("graphqlschema"), eq("system-1-billing"), sourcesCaptor.capture(),
                eq(OperationProtocol.GRAPHQL), anySet(), any()))
                .thenReturn(CompletableFuture.completedFuture(new SystemModel()));
        ObjectMapper mapper = new ObjectMapper();
        ProtocolExtractionService protocolExtractor = new ProtocolExtractionService(mapper, null);
        SpecificationGroupService groups = groupsWith(protocolExtractor);
        SpecificationImportService uploads = new SpecificationImportService(operationParserService,
                specificationGroupRepository, configParameterService, protocolExtractor, mapper,
                systemBaseService, systemModelService, groups, transactionHandler, null);
        MultipartFile[] files = new MultipartFile[]{
                new MockMultipartFile("files", "root.graphql", "text/plain",
                        "type Query { ping: String }".getBytes()),
                new MockMultipartFile("files", "extra.graphqls", "text/plain",
                        "extend type Query { pong: String }".getBytes())
        };

        SpecificationImportService.GroupImport result = uploads.importSpecificationGroup("system-1", "billing", null, files);

        assertThat(result.groupId()).isEqualTo("system-1-billing");
        assertThat(sourcesCaptor.getValue())
                .extracting(SpecificationSource::getName, SpecificationSource::isMainSource)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("root.graphql", true),
                        org.assertj.core.groups.Tuple.tuple("extra.graphqls", false));
    }

    @Test
    void rejectsMultipleAsyncApiRootFilesInSingleUploadWithFilenamesAndRecoveryAction() {
        when(systemBaseService.getByIdOrNull("system-1")).thenReturn(new IntegrationSystem("system-1"));
        ObjectMapper mapper = new ObjectMapper();
        ProtocolExtractionService protocolExtractor = new ProtocolExtractionService(mapper, new YAMLMapper());
        SpecificationGroupService groups = groupsWith(protocolExtractor);
        SpecificationImportService uploads = new SpecificationImportService(operationParserService,
                specificationGroupRepository, configParameterService, protocolExtractor, mapper,
                systemBaseService, systemModelService, groups, transactionHandler, null);
        String ordersYaml = """
                asyncapi: 2.6.0
                info: {title: Orders, version: '1.0.0'}
                servers:
                  broker: {url: 'kafka:9092', protocol: kafka}
                channels: {}
                """;
        String invoicesYaml = """
                asyncapi: 2.6.0
                info: {title: Invoices, version: '1.0.0'}
                servers:
                  broker: {url: 'kafka:9092', protocol: kafka}
                channels: {}
                """;
        MultipartFile[] files = new MultipartFile[]{
                new MockMultipartFile("files", "orders.yaml", "text/yaml", ordersYaml.getBytes()),
                new MockMultipartFile("files", "invoices.yaml", "text/yaml", invoicesYaml.getBytes())
        };

        assertThatThrownBy(() -> uploads.importSpecificationGroup("system-1", "events", null, files))
                .isInstanceOf(SpecificationImportException.class)
                .hasMessage("The upload contains more than one AsyncAPI definition (orders.yaml, invoices.yaml). "
                        + "Upload one definition and its dependencies at a time.");
    }
}
