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

package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.model.ParsedOperationImpl;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.IgnoreResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportEntityType;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionAction;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.system.ImportSystemResult;
import org.qubership.integration.platform.runtime.catalog.model.system.EnvironmentLabel;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.instructions.ImportInstruction;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Environment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.system.imports.ImportSystemStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportMode;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.system.SystemsCommitRequest;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.ChainService;
import org.qubership.integration.platform.runtime.catalog.service.EnvironmentService;
import org.qubership.integration.platform.runtime.catalog.service.SpecificationGroupService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelService;
import org.qubership.integration.platform.runtime.catalog.service.SystemService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.deserializer.ServiceDeserializer;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ArchiveWriter;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceSerializer;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;
import org.springframework.data.auditing.AuditingHandler;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemExportImportServiceTest {

    private static final String SYSTEM_ID = "system-id-1";
    private static final String SYSTEM_NAME = "Test System";
    private static final String ENV_ADDRESS_CHANGE_MESSAGE = "There are changes in environment address. Please redeploy affected chains (if any)";

    @Mock
    TransactionTemplate transactionTemplate;
    @Mock
    YAMLMapper yamlMapper;
    @Mock
    SystemService systemService;
    @Mock
    EnvironmentService environmentService;
    @Mock
    SystemModelService systemModelService;
    @Mock
    ActionsLogService actionLogger;
    @Mock
    AuditingHandler auditingHandler;
    @Mock
    ServiceSerializer serviceSerializer;
    @Mock
    ServiceDeserializer serviceDeserializer;
    @Mock
    ArchiveWriter archiveWriter;
    @Mock
    ImportSessionService importProgressService;
    @Mock
    ImportInstructionsService importInstructionsService;
    @Mock
    ElementHelperService elementHelperService;
    @Mock
    ChainService chainService;
    @Mock
    SpecificationGroupService specificationGroupService;
    @Mock
    ImportedOperationIds importedOperationIds;
    @Mock
    OperationSchemaExtractor schemaExtractor;

    @InjectMocks
    SystemExportImportService service;

    @Test
    @DisplayName("importOneSystemInTransaction creates a new system and returns CREATED status")
    void importOneSystemCreatesNewSystem() throws IOException {
        File file = mock(File.class);
        IntegrationSystem deserialized = buildSystem();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(deserialized);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(null);
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(SYSTEM_ID, result.getId());
        assertEquals(SYSTEM_NAME, result.getName());
        assertEquals(ImportSystemStatus.CREATED, result.getStatus());
        assertEquals("", result.getMessage());
        verify(systemService).create(deserialized, true);
        verify(systemService, never()).update(any());
    }

    @Test
    @DisplayName("importOneSystemInTransaction updates an existing system and returns UPDATED status")
    void importOneSystemUpdatesExistingSystem() throws IOException {
        File file = mock(File.class);
        IntegrationSystem deserialized = buildSystem(IntegrationSystemType.INTERNAL);
        IntegrationSystem oldSystem = IntegrationSystem.builder().id(SYSTEM_ID).name("Old Name").build();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(deserialized);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(oldSystem);
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, List.of(SYSTEM_ID), null);

        assertEquals(SYSTEM_ID, result.getId());
        assertEquals(SYSTEM_NAME, result.getName());
        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertEquals("", result.getMessage());
        verify(systemService).update(deserialized);
        verify(systemService, never()).create(any(), anyBoolean());
    }

    @Test
    void archiveAddsVersionToExistingGroupIdentifiedById() throws IOException {
        File file = mock(File.class);
        IntegrationSystem current = buildSystem(IntegrationSystemType.INTERNAL);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("payments").name("Payments").build();
        current.addSpecificationGroup(currentGroup);
        currentGroup.addSystemModel(SystemModel.builder().id("v1").name("Version 1").version("1").build());
        currentGroup.addSystemModel(SystemModel.builder().id("v2").name("Version 2").version("2").api(true).build());

        IntegrationSystem imported = buildSystem(IntegrationSystemType.INTERNAL);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("payments").name("Payments API").build();
        imported.addSpecificationGroup(importedGroup);
        importedGroup.addSystemModel(SystemModel.builder().id("v3").name("Version 3").version("3").api(true).build());

        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(imported);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(current);
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertEquals(List.of("v1", "v2", "v3"), currentGroup.getSystemModels().stream().map(SystemModel::getId).toList());
        assertEquals(currentGroup, currentGroup.getSystemModels().getLast().getSpecificationGroup());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void restoresSourcesWithoutChangingTheAllocatedOperationId(boolean missingRoot) throws IOException {
        IntegrationSystem current = wsdlSystem("payments", missingRoot ? null : "wsdl", missingRoot ? "schema" : null, "read");
        IntegrationSystem imported = wsdlSystem("payments", "wsdl", "schema", "read");
        OperationRepository repository = mock(OperationRepository.class);
        when(repository.findExistingIds(any())).thenReturn(Set.of("payment-read"));
        SystemModel model = firstModel(current);
        new ImportedOperationIds(repository).allocate(List.of(model));
        Operation operation = model.getOperations().getFirst();
        String allocated = operation.getId();
        when(schemaExtractor.readWsdlOperationLocators(firstModel(imported).getSpecificationSources())).thenReturn(
                Map.of("read", List.of(ParsedOperationImpl.builder().name("read")
                        .specification(operation.getSpecification()).build())));

        reimportWsdl(current, imported);

        assertEquals(List.of("wsdl", "schema"), model.getSpecificationSources().stream().map(SpecificationSource::getSource).toList());
        assertEquals(allocated, model.getOperations().getFirst().getId());
    }

    @Test
    void reimportRestoresOnlyMissingWsdlSourcesOfTheSameApi() throws IOException {
        IntegrationSystem current = wsdlSystem("payments", null, "billing schema", "read");
        IntegrationSystem imported = wsdlSystem("payments", "restored WSDL", "billing schema", "read");
        SystemModel model = firstModel(current);
        Operation originalOperation = model.getOperations().getFirst();
        SpecificationSource originalRoot = model.getSpecificationSources().getFirst();
        SpecificationSource originalCompanion = model.getSpecificationSources().getLast();
        when(schemaExtractor.readWsdlOperationLocators(firstModel(imported).getSpecificationSources())).thenReturn(
                Map.of("read", List.of(ParsedOperationImpl.builder().name("read")
                        .specification(originalOperation.getSpecification()).build())));

        ImportSystemResult result = reimportWsdl(current, imported);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertThat(result.getMessage(), containsString("Restored missing WSDL sources for API version 'payments-1.0'"));
        assertSame(model, firstModel(current));
        assertSame(originalOperation, model.getOperations().getFirst());
        assertSame(originalRoot, model.getSpecificationSources().getFirst());
        assertEquals("restored WSDL", originalRoot.getSource());
        assertSame(originalCompanion, model.getSpecificationSources().getLast());
        assertEquals("billing schema", originalCompanion.getSource());
        verify(auditingHandler).markModified(originalRoot);
        verify(auditingHandler, never()).markModified(originalCompanion);
    }

    @Test
    void reimportKeepsMissingSourcesWhenTheReplacementHasAMissingDependency() throws IOException {
        IntegrationSystem current = wsdlSystem("payments", null, "billing schema", "read");
        IntegrationSystem imported = wsdlSystem("payments", "replacement WSDL", "billing schema", "read");
        when(schemaExtractor.readWsdlOperationLocators(firstModel(imported).getSpecificationSources()))
                .thenThrow(new SpecificationParserException("Referenced WSDL source 'address.xsd' is missing"));

        ImportSystemResult result = reimportWsdl(current, imported);

        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertThat(result.getMessage(), containsString("address.xsd"));
        assertNull(firstModel(current).getSpecificationSources().getFirst().getSource());
    }

    @Test
    void reimportKeepsMissingSourcesWhenNoSavedLocatorMatchesTheReplacement() throws IOException {
        IntegrationSystem current = wsdlSystem("payments", null, "billing schema", "read");
        IntegrationSystem imported = wsdlSystem("payments", "replacement WSDL", "billing schema", "read");
        when(schemaExtractor.readWsdlOperationLocators(firstModel(imported).getSpecificationSources())).thenReturn(Map.of());

        ImportSystemResult result = reimportWsdl(current, imported);

        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertThat(result.getMessage(), containsString("payment-read"));
        assertNull(firstModel(current).getSpecificationSources().getFirst().getSource());
    }

    private enum SourceMismatch { COMPLETE_VERSION, INCOMPLETE_ARCHIVE, DIFFERENT_SOURCE, DIFFERENT_OPERATION, DIFFERENT_GROUP }

    @ParameterizedTest
    @EnumSource(SourceMismatch.class)
    void reimportPreservesWsdlSourcesWhenTheSavedVersionDoesNotMatch(SourceMismatch mismatch) throws IOException {
        IntegrationSystem current = wsdlSystem("payments", mismatch == SourceMismatch.COMPLETE_VERSION ? "saved WSDL" : null,
                "billing schema", "read");
        IntegrationSystem imported = wsdlSystem(mismatch == SourceMismatch.DIFFERENT_GROUP ? "other" : "payments",
                mismatch == SourceMismatch.INCOMPLETE_ARCHIVE ? null : "replacement WSDL",
                mismatch == SourceMismatch.DIFFERENT_SOURCE ? "different schema" : "billing schema",
                mismatch == SourceMismatch.DIFFERENT_OPERATION ? "readOther" : "read");
        SpecificationSource originalRoot = firstModel(current).getSpecificationSources().getFirst();
        String originalContent = originalRoot.getSource();

        ImportSystemResult result = reimportWsdl(current, imported);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertThat(result.getMessage(), containsString("It already exists in this service"));
        assertEquals(originalContent, originalRoot.getSource());
        assertEquals("billing schema", firstModel(current).getSpecificationSources().getLast().getSource());
        verify(auditingHandler, never()).markModified(originalRoot);
    }

    private ImportSystemResult reimportWsdl(IntegrationSystem current, IntegrationSystem imported) throws IOException {
        File file = mock(File.class);
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(imported);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(current);
        executeTransaction();
        return service.importOneSystemInTransaction(file, null, null, Set.of());
    }

    private static IntegrationSystem wsdlSystem(String groupId, String wsdl, String schema, String operationName) {
        IntegrationSystem system = IntegrationSystem.builder().id(SYSTEM_ID).name(SYSTEM_NAME)
                .integrationSystemType(IntegrationSystemType.INTERNAL).protocol(OperationProtocol.SOAP).build();
        SpecificationGroup group = SpecificationGroup.builder().id(groupId).name(groupId).build();
        SystemModel model = SystemModel.builder().id("payments-1.0").name("1.0").version("1.0").api(true).build();
        system.addSpecificationGroup(group);
        group.addSystemModel(model);
        model.addProvidedSpecificationSource(SpecificationSource.builder().id("wsdl").name("payments.wsdl")
                .archiveFilePath("source/payments.wsdl").isMainSource(true).source(wsdl).build());
        model.addProvidedSpecificationSource(SpecificationSource.builder().id("schema").name("billing.xsd")
                .archiveFilePath("source/billing.xsd").source(schema).build());
        model.addProvidedOperation(Operation.builder().id("payment-read").name(operationName).method("POST").path("/payments")
                .specification(JsonNodeFactory.instance.objectNode().put("binding", "Payments").put("protocol", "SOAP")).build());
        return system;
    }

    private static SystemModel firstModel(IntegrationSystem system) {
        return system.getSpecificationGroups().iterator().next().getSystemModels().getFirst();
    }

    @Test
    void archiveRejectsAnApiIdSharedByTwoServices(@TempDir Path archive) throws IOException {
        File first = createArchiveEntry(archive, "orders");
        File second = createArchiveEntry(archive, "billing");
        when(serviceDeserializer.readApiOwners(first, "orders")).thenReturn(Map.of("payments", "orders-group"));
        when(serviceDeserializer.readApiOwners(second, "billing")).thenReturn(Map.of("payments", "billing-group"));
        when(importInstructionsService.getAllImportInstructions()).thenReturn(List.of());
        File instructions = archive.resolve("instructions.yaml").toFile();
        File directory = archive.toFile();
        SystemsCommitRequest request = new SystemsCommitRequest();

        ApiOwnershipException error = assertThrows(ApiOwnershipException.class,
                () -> service.verifyArchiveApiOwnership(directory, request, instructions));

        assertAll(
                () -> assertThat(error.getMessage(), containsString("API payments")),
                () -> assertThat(error.getMessage(), containsString("orders-group")),
                () -> assertThat(error.getMessage(), containsString("billing-group"))
        );
        verifyNoInteractions(systemService);
    }

    @Test
    void validatesOnlySelectedServicesWithoutAnIgnoreInstruction(@TempDir Path archive) throws IOException {
        File selected = createArchiveEntry(archive, "orders");
        createArchiveEntry(archive, "billing");
        createArchiveEntry(archive, "inventory");
        File instructions = Files.createFile(archive.resolve("instructions.yaml")).toFile();
        when(importInstructionsService.getImportInstructionsForPreview(instructions)).thenReturn(List.of(
                instruction("billing", ImportEntityType.SERVICE, ImportInstructionAction.IGNORE),
                instruction("orders", ImportEntityType.CHAIN, ImportInstructionAction.IGNORE)
        ));
        when(serviceDeserializer.readApiOwners(selected, "orders")).thenReturn(Map.of("payments", "orders-group"));
        SystemsCommitRequest request = new SystemsCommitRequest();
        request.setImportMode(ImportMode.PARTIAL);
        request.setSystemIds(List.of("orders", "billing"));

        service.verifyArchiveApiOwnership(archive.toFile(), request, instructions);

        verify(systemModelService).findArchiveOwnershipConflict(eq(Map.of("payments", "orders-group")), any());
        verify(serviceDeserializer, never()).readApiOwners(any(), eq("billing"));
        verify(serviceDeserializer, never()).readApiOwners(any(), eq("inventory"));
    }

    @Test
    void zipImportReportsIgnoredServicesAndCreatesSelectedService() throws IOException {
        IntegrationSystem imported = buildSystem();
        MockMultipartFile file = archiveOf(SYSTEM_ID, "ignored-service");
        when(importInstructionsService.performServiceIgnoreInstructions(Set.of(SYSTEM_ID, "ignored-service"), false))
                .thenReturn(new IgnoreResult(Set.of(SYSTEM_ID), List.of()));
        when(serviceDeserializer.readApiOwners(any(), eq(SYSTEM_ID))).thenReturn(Map.of("payments", "orders-group"));
        when(yamlMapper.readTree(any(File.class))).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(any())).thenReturn(imported);
        executeTransaction();

        List<ImportSystemResult> results = service.importSystemRequest(file, List.of(SYSTEM_ID), null, Set.of());

        assertEquals(2, results.size());
        assertEquals(Map.of(SYSTEM_ID, ImportSystemStatus.CREATED, "ignored-service", ImportSystemStatus.IGNORED),
                Map.of(results.getFirst().getId(), results.getFirst().getStatus(),
                        results.getLast().getId(), results.getLast().getStatus()));
        verify(systemService).create(imported, true);
    }

    @Test
    void zipImportReportsOwnershipConflictBeforeSavingAnyService() throws IOException {
        MockMultipartFile file = archiveOf(SYSTEM_ID);
        when(importInstructionsService.performServiceIgnoreInstructions(Set.of(SYSTEM_ID), false))
                .thenReturn(new IgnoreResult(Set.of(SYSTEM_ID), List.of()));
        when(serviceDeserializer.readApiOwners(any(), eq(SYSTEM_ID)))
                .thenReturn(Map.of("payments", "orders"));
        when(systemModelService.findArchiveOwnershipConflict(eq(Map.of("payments", "orders")), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(java.util.Optional.of(new SystemModelService.ArchiveOwnershipConflict(
                        "payments", "API payments belongs to another group")));
        executeTransaction();

        List<ImportSystemResult> results = service.importSystemRequest(file, null, null, Set.of());

        assertEquals(1, results.size());
        ImportSystemResult error = results.getFirst();
        assertAll(
                () -> assertEquals(SYSTEM_ID, error.getId()),
                () -> assertEquals(ImportSystemStatus.ERROR, error.getStatus()),
                () -> assertThat(error.getMessage(), containsString("API payments"))
        );
        verifyNoInteractions(systemService);
    }

    @Test
    void inheritsCurrentProtocolWhenLegacyArchiveOmitsIt() throws IOException {
        IntegrationSystem current = systemWithHttpApi();
        IntegrationSystem imported = buildSystem(IntegrationSystemType.INTERNAL);
        File file = stubSystemImport(imported, current);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertAll(
                () -> assertEquals(ImportSystemStatus.UPDATED, result.getStatus()),
                () -> assertEquals(OperationProtocol.HTTP, imported.getProtocol())
        );
        verify(systemService).update(imported);
    }

    @Test
    void rejectsChangingProtocolOfAServiceWithAnApi() throws IOException {
        IntegrationSystem current = systemWithHttpApi();
        IntegrationSystem imported = buildSystem(IntegrationSystemType.INTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        File file = stubSystemImport(imported, current);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertAll(
                () -> assertEquals(ImportSystemStatus.ERROR, result.getStatus()),
                () -> assertThat(result.getMessage(), containsString("cannot import protocol GRPC"))
        );
        verify(systemService, never()).update(any());
    }

    @Test
    @DisplayName("importOneSystemInTransaction skips a system that is not present in the systemIds filter")
    void importOneSystemReturnsNullWhenSystemNotInFilteredList() throws IOException {
        File file = mock(File.class);
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, List.of("other-system-id"), null);

        assertNull(result);
        verify(serviceDeserializer, never()).deserializeSystem(any());
        verifyNoInteractions(systemService);
    }

    @Test
    @DisplayName("importOneSystemInTransaction returns ERROR result when yaml reading fails")
    void importOneSystemReturnsErrorWhenYamlReadFails() throws IOException {
        File file = mock(File.class);
        when(yamlMapper.readTree(file)).thenThrow(new IOException("Failed to read yaml"));

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertEquals("Failed to read yaml", result.getMessage());
        assertNull(result.getId());
        assertEquals("", result.getName());
        verifyNoInteractions(transactionTemplate);
    }

    @Test
    @DisplayName("importOneSystemInTransaction returns ERROR result when the system id is missing in the file")
    void importOneSystemReturnsErrorWhenSystemIdMissing() throws IOException {
        File file = mock(File.class);
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("name", SYSTEM_NAME);
        when(yamlMapper.readTree(file)).thenReturn(node);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertEquals("Missing id field in system file", result.getMessage());
        assertNull(result.getId());
        assertEquals("", result.getName());
    }

    @Test
    @DisplayName("importOneSystemInTransaction returns ERROR result with base system info when deserialization fails")
    void importOneSystemReturnsErrorWhenDeserializationFails() throws IOException {
        File file = mock(File.class);
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenThrow(new RuntimeException("Deserialization failed"));

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(SYSTEM_ID, result.getId());
        assertEquals(SYSTEM_NAME, result.getName());
        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertEquals("Deserialization failed", result.getMessage());
    }

    @Test
    @DisplayName("importOneSystemInTransaction returns ERROR result with the exception message when saving fails")
    void importOneSystemReturnsErrorWhenSaveFails() throws IOException {
        File file = mock(File.class);
        IntegrationSystem deserialized = buildSystem();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(deserialized);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(null);
        when(systemService.create(deserialized, true)).thenThrow(new RuntimeException("Save failed"));
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(SYSTEM_ID, result.getId());
        assertEquals(SYSTEM_NAME, result.getName());
        assertEquals(ImportSystemStatus.ERROR, result.getStatus());
        assertEquals("Save failed", result.getMessage());
    }

    @Test
    @DisplayName("importOneSystemInTransaction reports a warning when an environment address is changed")
    void importOneSystemReportsEnvironmentAddressChange() throws IOException {
        File file = mock(File.class);
        IntegrationSystem newSystem = buildSystem(IntegrationSystemType.INTERNAL);
        Environment newEnvironment = Environment.builder().id("env-new").address("new-address").build();
        newSystem.addEnvironment(newEnvironment);

        IntegrationSystem oldSystem = IntegrationSystem.builder().id(SYSTEM_ID).name(SYSTEM_NAME).build();
        oldSystem.addEnvironment(Environment.builder().id("env-old").address("old-address").build());

        Chain chain = Chain.builder().id("chain-1").build();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(newSystem);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(oldSystem);
        when(elementHelperService.findChainBySystemId(SYSTEM_ID)).thenReturn(List.of(chain));
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertThat(result.getMessage(), containsString(ENV_ADDRESS_CHANGE_MESSAGE));
        verify(chainService).markChainAsUnsaved(chain);
        verify(systemService).update(newSystem);
    }

    @Test
    @DisplayName("importOneSystemInTransaction updates an external system merging missing environments and inheriting the active environment")
    void importOneSystemUpdatesExternalSystemMergesMissingEnvironmentsAndInheritsActiveEnvironmentId()
            throws IOException {
        File file = mock(File.class);
        IntegrationSystem newSystem = buildSystem(IntegrationSystemType.EXTERNAL);
        IntegrationSystem oldSystem = IntegrationSystem.builder()
                .id(SYSTEM_ID)
                .name(SYSTEM_NAME)
                .activeEnvironmentId("env-1")
                .build();
        Environment oldEnvironment = Environment.builder().id("env-1").address("addr").labels(new ArrayList<>())
                .build();
        oldSystem.addEnvironment(oldEnvironment);
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(newSystem);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(oldSystem);
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertEquals("", result.getMessage());
        assertEquals("env-1", newSystem.getActiveEnvironmentId());
        assertEquals(1, newSystem.getEnvironments().size());
        assertSame(oldEnvironment, newSystem.getEnvironments().get(0));
        verify(systemService).update(newSystem);
    }

    @Test
    @DisplayName("importOneSystemInTransaction marks chains as unsaved when an external system active environment changes")
    void importOneSystemUpdatesExternalSystemMarksChainUnsavedWhenActiveEnvironmentChanged() throws IOException {
        File file = mock(File.class);
        IntegrationSystem newSystem = buildSystem(IntegrationSystemType.EXTERNAL);
        Environment newEnvironment = Environment.builder().id("env-1").address("new-address").labels(new ArrayList<>())
                .build();
        newSystem.addEnvironment(newEnvironment);

        IntegrationSystem oldSystem = IntegrationSystem.builder()
                .id(SYSTEM_ID)
                .name(SYSTEM_NAME)
                .activeEnvironmentId("env-1")
                .build();
        oldSystem.addEnvironment(
                Environment.builder().id("env-1").address("old-address").labels(new ArrayList<>()).build());

        Chain chain = Chain.builder().id("chain-1").build();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(newSystem);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(oldSystem);
        when(elementHelperService.findChainBySystemId(SYSTEM_ID)).thenReturn(List.of(chain));
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertEquals("env-1", newSystem.getActiveEnvironmentId());
        verify(chainService).markChainAsUnsaved(chain);
        verify(systemService).update(newSystem);
    }

    @Test
    @DisplayName("importOneSystemInTransaction activates an external system environment by deploy label")
    void importOneSystemUpdatesExternalSystemActivatesEnvironmentByDeployLabel() throws IOException {
        File file = mock(File.class);
        IntegrationSystem newSystem = buildSystem(IntegrationSystemType.EXTERNAL);
        Environment environment = Environment.builder().id("env-1").labels(List.of(EnvironmentLabel.PRODUCTION))
                .build();
        newSystem.addEnvironment(environment);

        IntegrationSystem oldSystem = IntegrationSystem.builder().id(SYSTEM_ID).name(SYSTEM_NAME).build();
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(newSystem);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(oldSystem);
        executeTransaction();

        ImportSystemResult result = service.importOneSystemInTransaction(file, "PRODUCTION", null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        assertEquals("env-1", newSystem.getActiveEnvironmentId());
        verify(systemService).update(newSystem);
    }

    @Test
    void compilesGrpcLibrariesBeforeAcquiringGroupLock() throws IOException {
        IntegrationSystem current = buildSystem(IntegrationSystemType.EXTERNAL);
        current.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("billing").name("Billing").build();
        current.addSpecificationGroup(currentGroup);

        IntegrationSystem imported = buildSystem(IntegrationSystemType.EXTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("billing").name("Billing").build();
        imported.addSpecificationGroup(importedGroup);
        SystemModel newModel = SystemModel.builder().id("billing-v2").name("2.0").version("2.0").api(true).build();
        SpecificationSource proto = SpecificationSource.builder().name("billing.proto").source("syntax = \"proto3\";").build();
        newModel.addProvidedSpecificationSource(proto);
        importedGroup.addSystemModel(newModel);

        byte[] jar = new byte[]{1, 2, 3};
        when(systemModelService.compileGrpcLibrary(newModel.getId(), newModel.getSpecificationSources())).thenReturn(jar);
        File file = stubSystemImport(imported, current);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        InOrder order = inOrder(systemModelService, specificationGroupService);
        order.verify(systemModelService).compileGrpcLibrary(newModel.getId(), newModel.getSpecificationSources());
        order.verify(specificationGroupService).lockForImport(List.of("billing"));
        order.verify(systemModelService).attachCompiledLibrary(newModel, jar);
        verify(systemModelService, never()).patchModelWithCompiledLibrary(newModel);
    }

    @Test
    void preserveApiProtocolLocksAndRefreshesServiceToCatchConcurrentNativeUpload() throws IOException {
        IntegrationSystem current = buildSystem(IntegrationSystemType.EXTERNAL);
        current.setProtocol(null);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("orders").name("Orders").build();
        current.addSpecificationGroup(currentGroup);

        IntegrationSystem imported = buildSystem(IntegrationSystemType.EXTERNAL);
        imported.setProtocol(OperationProtocol.HTTP);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("orders").name("Orders").build();
        imported.addSpecificationGroup(importedGroup);
        importedGroup.addSystemModel(SystemModel.builder().id("orders-v1").name("1.0").version("1.0").api(true).build());

        doAnswer(invocation -> {
            current.setProtocol(OperationProtocol.SOAP);
            currentGroup.addSystemModel(SystemModel.builder().id("soap-v1").name("1.0").version("1.0").api(true).build());
            return null;
        }).when(systemService).lockAndRefresh(current);
        File file = stubSystemImport(imported, current);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertAll(
                () -> assertEquals(ImportSystemStatus.ERROR, result.getStatus()),
                () -> assertThat(result.getMessage(), containsString("SOAP")),
                () -> assertThat(result.getMessage(), containsString("HTTP"))
        );
        verify(systemService).lockAndRefresh(current);
        verify(systemService, never()).update(any());
    }

    @Test
    void reimportingUnchangedGrpcVersionsDoesNotInvokeCompiler() throws IOException {
        IntegrationSystem current = buildSystem(IntegrationSystemType.INTERNAL);
        current.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("grpc-grp").name("gRPC").build();
        currentGroup.addSystemModel(SystemModel.builder().id("grpc-v1").name("1.0").version("1.0").api(true).build());
        currentGroup.addSystemModel(SystemModel.builder().id("grpc-v2").name("2.0").version("2.0").api(true).build());
        current.addSpecificationGroup(currentGroup);

        IntegrationSystem imported = buildSystem(IntegrationSystemType.INTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("grpc-grp").name("gRPC").build();
        importedGroup.addSystemModel(SystemModel.builder().id("grpc-v1").name("1.0").version("1.0").api(true).build());
        importedGroup.addSystemModel(SystemModel.builder().id("grpc-v2-different-id").name("2.0").version("2.0").api(true).build());
        imported.addSpecificationGroup(importedGroup);

        File file = stubSystemImport(imported, current);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        verify(systemModelService, never()).compileGrpcLibrary(any(), any());
    }

    @Test
    void mixedGrpcImportCompilesOnlyNewVersionOutsideSharedImportMonitor() throws Exception {
        IntegrationSystem current = buildSystem(IntegrationSystemType.INTERNAL);
        current.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("grpc-grp").name("gRPC").build();
        currentGroup.addSystemModel(SystemModel.builder().id("grpc-v1").name("1.0").version("1.0").api(true).build());
        current.addSpecificationGroup(currentGroup);

        IntegrationSystem imported = buildSystem(IntegrationSystemType.INTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("grpc-grp").name("gRPC").build();
        SystemModel existingModel = SystemModel.builder().id("grpc-v1").name("1.0").version("1.0").api(true).build();
        SystemModel newModel = SystemModel.builder().id("grpc-v2").name("2.0").version("2.0").api(true).build();
        importedGroup.addSystemModel(existingModel);
        importedGroup.addSystemModel(newModel);
        imported.addSpecificationGroup(importedGroup);

        File grpcFile = stubSystemImport(imported, current);

        File otherFile = mock(File.class);
        IntegrationSystem otherSystem = IntegrationSystem.builder()
                .id("other-sys").name("Other").integrationSystemType(IntegrationSystemType.INTERNAL).build();
        when(yamlMapper.readTree(otherFile)).thenReturn(systemNode("other-sys", "Other"));
        when(serviceDeserializer.deserializeSystem(otherFile)).thenReturn(otherSystem);
        when(systemService.getByIdOrNull("other-sys")).thenReturn(null);

        java.util.concurrent.CountDownLatch compileStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseCompile = new java.util.concurrent.CountDownLatch(1);
        when(systemModelService.compileGrpcLibrary(eq("grpc-v2"), any())).thenAnswer(invocation -> {
            compileStarted.countDown();
            releaseCompile.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return new byte[]{1, 2, 3};
        });

        java.util.concurrent.CompletableFuture<ImportSystemResult> grpcImport =
                java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> service.importOneSystemInTransaction(grpcFile, null, null, null));
        org.junit.jupiter.api.Assertions.assertTrue(compileStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));

        // While gRPC compilation is blocked, an unrelated service archive must still finish.
        ImportSystemResult otherResult = service.importOneSystemInTransaction(otherFile, null, null, null);
        assertEquals(ImportSystemStatus.CREATED, otherResult.getStatus());

        releaseCompile.countDown();
        ImportSystemResult grpcResult = grpcImport.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(ImportSystemStatus.UPDATED, grpcResult.getStatus());
        verify(systemModelService, org.mockito.Mockito.times(1)).compileGrpcLibrary(eq("grpc-v2"), any());
        verify(systemModelService).attachCompiledLibrary(eq(newModel), any());
    }

    @Test
    void compilesAVersionRemovedAfterTheGrpcSnapshotOutsideTheSaveMonitor() throws IOException {
        IntegrationSystem current = buildSystem(IntegrationSystemType.EXTERNAL);
        current.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup currentGroup = SpecificationGroup.builder().id("billing").name("Billing").build();
        SystemModel installed = SystemModel.builder().id("billing-v1").name("1.0").version("1.0").api(true).build();
        currentGroup.addSystemModel(installed);
        current.addSpecificationGroup(currentGroup);

        IntegrationSystem imported = buildSystem(IntegrationSystemType.EXTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup importedGroup = SpecificationGroup.builder().id("billing").name("Billing").build();
        SystemModel first = SystemModel.builder().id("billing-v1").name("1.0").version("1.0").api(true).build();
        SystemModel second = SystemModel.builder().id("billing-v2").name("2.0").version("2.0").api(true).build();
        importedGroup.addSystemModel(first);
        importedGroup.addSystemModel(second);
        imported.addSpecificationGroup(importedGroup);

        File archive = stubSystemImport(imported, current);
        byte[] jar = {1, 2, 3};
        when(systemModelService.compileGrpcLibrary(eq(second.getId()), any())).thenAnswer(invocation -> {
            currentGroup.getSystemModels().remove(installed);
            return jar;
        });
        when(systemModelService.compileGrpcLibrary(eq(first.getId()), any())).thenAnswer(invocation -> {
            org.junit.jupiter.api.Assertions.assertFalse(Thread.holdsLock(service));
            return jar;
        });

        ImportSystemResult result = service.importOneSystemInTransaction(archive, null, null, null);

        assertEquals(ImportSystemStatus.UPDATED, result.getStatus());
        verify(systemModelService).attachCompiledLibrary(first, jar);
        verify(systemModelService).attachCompiledLibrary(second, jar);
        verify(systemModelService, never()).patchModelWithCompiledLibrary(any());
    }

    @Test
    void grpcCompilationFailureDiagnosticsIdentifyServiceAndEachApiVersion() throws IOException {
        IntegrationSystem imported = buildSystem(IntegrationSystemType.EXTERNAL);
        imported.setProtocol(OperationProtocol.GRPC);
        SpecificationGroup group = SpecificationGroup.builder().id("orders").name("Orders").build();
        SystemModel v1 = SystemModel.builder().id("orders-v1").name("1.0").version("1.0").api(true).build();
        SystemModel v2 = SystemModel.builder().id("orders-v2").name("2.0").version("2.0").api(true).build();
        group.addSystemModel(v1);
        group.addSystemModel(v2);
        imported.addSpecificationGroup(group);

        when(systemModelService.compileGrpcLibrary(eq("orders-v1"), any()))
                .thenThrow(new RuntimeException("Failed to generate source code."));
        when(systemModelService.compileGrpcLibrary(eq("orders-v2"), any()))
                .thenThrow(new RuntimeException("Failed to generate source code."));
        File file = stubSystemImport(imported, null);

        ImportSystemResult result = service.importOneSystemInTransaction(file, null, null, null);

        assertAll(
                () -> assertEquals(ImportSystemStatus.ERROR, result.getStatus()),
                () -> assertThat(result.getMessage(), containsString(
                        "Cannot compile the gRPC library for service " + SYSTEM_ID + ", API version orders-v1. "
                                + "Check the Protobuf compiler output for the failing source, then retry the import.")),
                () -> assertThat(result.getMessage(), containsString(
                        "Cannot compile the gRPC library for service " + SYSTEM_ID + ", API version orders-v2. "
                                + "Check the Protobuf compiler output for the failing source, then retry the import."))
        );
    }

    private void executeTransaction() {
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<Object> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });
    }

    private File stubSystemImport(IntegrationSystem imported, IntegrationSystem current) throws IOException {
        File file = mock(File.class);
        when(yamlMapper.readTree(file)).thenReturn(systemNode(SYSTEM_ID, SYSTEM_NAME));
        when(serviceDeserializer.deserializeSystem(file)).thenReturn(imported);
        when(systemService.getByIdOrNull(SYSTEM_ID)).thenReturn(current);
        executeTransaction();
        return file;
    }

    private IntegrationSystem systemWithHttpApi() {
        IntegrationSystem system = buildSystem(IntegrationSystemType.INTERNAL);
        system.setProtocol(OperationProtocol.HTTP);
        SpecificationGroup group = SpecificationGroup.builder().id("payments").name("Payments").build();
        group.addSystemModel(SystemModel.builder().id("payments-v1").name("Version 1").version("1").api(true).build());
        system.addSpecificationGroup(group);
        return system;
    }

    private static File createArchiveEntry(Path archive, String serviceId) throws IOException {
        Path services = Files.createDirectories(archive.resolve("services"));
        return Files.createFile(services.resolve(serviceId + ".service.cip.yaml")).toFile();
    }

    private static ImportInstruction instruction(String id, ImportEntityType type, ImportInstructionAction action) {
        return ImportInstruction.builder().id(id).entityType(type).action(action).build();
    }

    private static MockMultipartFile archiveOf(String... serviceIds) throws IOException {
        ByteArrayOutputStream contents = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(contents)) {
            for (String id : serviceIds) {
                zip.putNextEntry(new ZipEntry("services/" + id + ".service.cip.yaml"));
                zip.closeEntry();
            }
        }
        return new MockMultipartFile("file", "services.zip", "application/zip", contents.toByteArray());
    }

    private IntegrationSystem buildSystem() {
        return buildSystem(null);
    }

    private IntegrationSystem buildSystem(IntegrationSystemType type) {
        return IntegrationSystem.builder()
                .id(SYSTEM_ID)
                .name(SYSTEM_NAME)
                .integrationSystemType(type)
                .build();
    }

    private ObjectNode systemNode(String id, String name) {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("id", id);
        node.put("name", name);
        return node;
    }
}
