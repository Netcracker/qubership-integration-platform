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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.system.ApiOwnershipException;
import org.qubership.integration.platform.io.readers.system.IntegrationSystemReader.UnreadableServiceDocumentException;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.ServicesNotFoundException;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportSystemsAndInstructionsResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.IgnoreResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportEntityType;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionAction;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionsConfig;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.system.ImportSystemResult;
import org.qubership.integration.platform.runtime.catalog.model.system.EnvironmentLabel;
import org.qubership.integration.platform.runtime.catalog.model.system.IntegrationSystemType;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.SystemModelSource;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.ExportedSystemObject;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.AbstractLabel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.instructions.ImportInstruction;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.*;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.system.imports.ImportSystemStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.system.imports.SystemDeserializationResult;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.system.imports.remote.SystemCompareAction;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportMode;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.system.SystemsCommitRequest;
import org.qubership.integration.platform.runtime.catalog.service.*;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.deserializer.ServiceDeserializer;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ArchiveWriter;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer.ServiceSerializer;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.auditing.AuditingHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.CollectionUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Objects.isNull;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.SERVICE_YAML_NAME_POSTFIX;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ZIP_EXTENSION;
import static org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils.*;
import static org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED;

@Service
@Slf4j
@Transactional
public class SystemExportImportService {
    private static final String LIB_COMPILATION_ERROR = "Failed to compile libraries for service specifications: ";
    private static final String SYSTEM_SAVED_DDL_ERROR = "System has been saved, but with DDL script execution error. ";
    private static final String CHAINS_REDEPLOY_NEEDED_MSG = "There are changes in environment address. Please redeploy affected chains (if any)";
    private static final String SPECIFICATION_EXISTS_ERROR_MESSAGE_START = "Specification with the version '";
    private static final String SPECIFICATION_EXISTS_BY_ID_ERROR_MESSAGE_START = "Specification with id '";
    private static final String SPECIFICATION_EXISTS_ERROR_MESSAGE_END = "' was not imported. ";
    private static final List<IntegrationSystemType> SINGLE_ENVIRONMENT_SERVICE_TYPES = List
            .of(IntegrationSystemType.INTERNAL, IntegrationSystemType.IMPLEMENTED);
    protected static final String CONFIG_DEPLOY_LABELS = "deployLabels";

    private final TransactionTemplate transactionTemplate;
    private final YAMLMapper yamlMapper;
    private final SystemService systemService;
    private final SystemModelService systemModelService;
    private final EnvironmentService environmentService;
    protected final ActionsLogService actionLogger;
    private final AuditingHandler auditingHandler;
    private final ServiceSerializer serviceSerializer;
    private final ServiceDeserializer serviceDeserializer;
    private final ArchiveWriter archiveWriter;
    private final FileMigrationService fileMigrationService;
    private final ImportSessionService importProgressService;
    private final ImportInstructionsService importInstructionsService;
    private final ElementHelperService elementHelperService;
    private final ChainService chainService;
    private final SpecificationGroupService specificationGroupService;
    private final ImportedOperationIds importedOperationIds;
    private final OperationSchemaExtractor schemaExtractor;

    @Value("${cip.export.remove-unused-specifications}")
    private boolean removeUnusedSpecs;

    @Autowired
    public SystemExportImportService(
            TransactionTemplate transactionTemplate,
            SystemService systemService,
            EnvironmentService environmentService,
            SystemModelService systemModelService,
            YAMLMapper yamlExportImportMapper,
            ActionsLogService actionLogger,
            AuditingHandler jpaAuditingHandler,
            ServiceSerializer serviceSerializer,
            ServiceDeserializer serviceDeserializer,
            ArchiveWriter archiveWriter,
            FileMigrationService fileMigrationService,
            ImportSessionService importProgressService,
            ImportInstructionsService importInstructionsService,
            ElementHelperService elementHelperService,
            ChainService chainService,
            SpecificationGroupService specificationGroupService,
            ImportedOperationIds importedOperationIds,
            OperationSchemaExtractor schemaExtractor
    ) {
        this.transactionTemplate = transactionTemplate;
        this.yamlMapper = yamlExportImportMapper;
        this.systemService = systemService;
        this.environmentService = environmentService;
        this.systemModelService = systemModelService;
        this.actionLogger = actionLogger;
        this.auditingHandler = jpaAuditingHandler;
        this.serviceSerializer = serviceSerializer;
        this.serviceDeserializer = serviceDeserializer;
        this.archiveWriter = archiveWriter;
        this.fileMigrationService = fileMigrationService;
        this.importProgressService = importProgressService;
        this.importInstructionsService = importInstructionsService;
        this.elementHelperService = elementHelperService;
        this.chainService = chainService;
        this.specificationGroupService = specificationGroupService;
        this.importedOperationIds = importedOperationIds;
        this.schemaExtractor = schemaExtractor;
    }

    private ExportedSystemObject exportOneSystem(IntegrationSystem system, Set<String> selectedVersionIds, boolean legacy) {
        try {
            return serviceSerializer.serialize(system, selectedVersionIds, legacy);
        } catch (IllegalArgumentException e) {
            String message = "Cannot serialize service " + system.getId() + ". " + e.getMessage();
            log.error(message, e);
            throw new IllegalStateException(message, e);
        }
    }

    public byte[] exportSystemsRequest(List<String> systemIds, List<String> usedSystemModelIds) {
        List<IntegrationSystem> systems = new ArrayList<>();
        if (systemIds == null) {
            systems.addAll(systemService.getAll());
        } else {
            systems.addAll(systemIds.stream().map(systemService::getByIdOrNull).filter(Objects::nonNull)
                    .toList());
        }
        if (systems.isEmpty()) {
            return null;
        }

        Set<String> selectedVersionIds = removeUnusedSpecs && !CollectionUtils.isEmpty(usedSystemModelIds)
                ? Set.copyOf(usedSystemModelIds) : null;
        boolean legacy = fileMigrationService.isLegacyExport();
        List<ExportedSystemObject> exportedSystems = systems.stream()
                .map(system -> exportOneSystem(system, selectedVersionIds, legacy)).toList();
        byte[] archive = archiveWriter.writeArchive(exportedSystems);
        for (IntegrationSystem system : systems) {
            logSystemExportImport(system, null, LogOperation.EXPORT);
        }

        return archive;
    }

    public List<ImportSystemResult> getSystemsImportPreviewRequest(MultipartFile file) {
        List<ImportSystemResult> response = new ArrayList<>();
        String fileExtension = FilenameUtils.getExtension(file.getOriginalFilename());
        if (ZIP_EXTENSION.equalsIgnoreCase(fileExtension)) {
            String exportDirectory = Paths.get(FileUtils.getTempDirectory().getAbsolutePath(),
                    UUID.randomUUID().toString()).toString();
            List<File> extractedSystemFiles = new ArrayList<>();

            try (InputStream fs = file.getInputStream()) {
                extractedSystemFiles = extractSystemsFromZip(fs, exportDirectory, SERVICE_YAML_NAME_POSTFIX);
            } catch (ServicesNotFoundException e) {
                deleteFile(exportDirectory);
            } catch (IOException e) {
                deleteFile(exportDirectory);
                throw new RuntimeException("Unexpected error while archive unpacking: " + e.getMessage(), e);
            } catch (RuntimeException e) {
                deleteFile(exportDirectory);
                throw e;
            }

            ImportInstructionsConfig instructionsConfig = importInstructionsService
                    .getServiceImportInstructionsConfig(Set.of(ImportInstructionAction.IGNORE));
            for (File singleSystemFile : extractedSystemFiles) {
                response.add(getSystemChanges(singleSystemFile, instructionsConfig));
            }
            deleteFile(exportDirectory);
        } else {
            throw new RuntimeException("Unsupported file extension: " + fileExtension);
        }

        return response;
    }

    public List<ImportSystemResult> getSystemsImportPreview(File importDirectory, ImportInstructionsConfig instructionsConfig) {
        List<File> systemsFiles;
        try {
            systemsFiles = extractSystemsFromImportDirectory(importDirectory.getAbsolutePath(), SERVICE_YAML_NAME_POSTFIX);
        } catch (Exception e) {
            throw new RuntimeException("Error while extracting systems", e);
        }

        List<ImportSystemResult> importSystemResults = new ArrayList<>();
        for (File systemFile : systemsFiles) {
            importSystemResults.add(getSystemChanges(systemFile, instructionsConfig));
        }

        return importSystemResults;
    }

    protected ImportSystemResult getSystemChanges(File mainSystemFile, ImportInstructionsConfig instructionsConfig) {
        ImportSystemResult resultSystemCompareDTO;

        String systemId = null;
        String systemName = null;

        try {
            JsonNode serviceNode = yamlMapper.readTree(mainSystemFile);
            SystemDeserializationResult deserializationResult = getBaseSystemDeserializationResult(serviceNode);
            IntegrationSystem baseSystem = deserializationResult.getSystem();
            systemId = baseSystem.getId();
            systemName = baseSystem.getName();
            Long systemModifiedWhen = baseSystem.getModifiedWhen() != null ? baseSystem.getModifiedWhen().getTime() : 0;
            ImportInstructionAction instructionAction = instructionsConfig.getIgnore().contains(systemId)
                    ? ImportInstructionAction.IGNORE
                    : null;

            resultSystemCompareDTO = ImportSystemResult.builder()
                    .id(systemId)
                    .modified(systemModifiedWhen)
                    .instructionAction(instructionAction)
                    .build();

            setCompareSystemResult(baseSystem, resultSystemCompareDTO);
        } catch (RuntimeException | IOException e) {
            log.error("Exception while system compare: ", e);
            resultSystemCompareDTO = ImportSystemResult.builder()
                    .id(systemId)
                    .name(systemName)
                    .requiredAction(SystemCompareAction.ERROR)
                    .message("Exception while system compare: " + e.getMessage())
                    .build();
        }
        return resultSystemCompareDTO;
    }

    private void setCompareSystemResult(IntegrationSystem system, ImportSystemResult resultSystemCompareDTO) {
        IntegrationSystem oldSystem = systemService.getByIdOrNull(system.getId());
        if (oldSystem == null) {
            resultSystemCompareDTO.setName(system.getName());
            resultSystemCompareDTO.setRequiredAction(SystemCompareAction.CREATE);
        } else {
            resultSystemCompareDTO.setName(oldSystem.getName());
            resultSystemCompareDTO.setRequiredAction(SystemCompareAction.UPDATE);
        }
    }

    @Transactional(propagation = NOT_SUPPORTED)
    public List<ImportSystemResult> importSystemRequest(MultipartFile importFile, List<String> systemIds, String deployLabel, Set<String> technicalLabels) {
        List<ImportSystemResult> response = new ArrayList<>();
        String fileExtension = FilenameUtils.getExtension(importFile.getOriginalFilename());
        logSystemExportImport(null, importFile.getOriginalFilename(), LogOperation.IMPORT);
        if (ZIP_EXTENSION.equalsIgnoreCase(fileExtension)) {
            String exportDirectory = Paths.get(FileUtils.getTempDirectory().getAbsolutePath(),
                    UUID.randomUUID().toString()).toString();
            List<File> extractedSystemFiles;

            try (InputStream fs = importFile.getInputStream()) {
                extractedSystemFiles = extractSystemsFromZip(fs, exportDirectory, SERVICE_YAML_NAME_POSTFIX);
            } catch (IOException e) {
                deleteFile(exportDirectory);
                throw new RuntimeException("Unexpected error while archive unpacking: " + e.getMessage(), e);
            } catch (RuntimeException e) {
                deleteFile(exportDirectory);
                throw e;
            }

            try {
                Set<String> servicesToImport = importInstructionsService.performServiceIgnoreInstructions(
                                extractedSystemFiles.stream()
                                        .map(ExportImportUtils::extractSystemIdFromFileName)
                                        .collect(Collectors.toSet()),
                                false)
                        .idsToImport();
                ImportSystemResult ownershipError = transactionTemplate.execute(status ->
                        validateApiOwnership(extractedSystemFiles, servicesToImport, systemIds, null));
                if (ownershipError != null) {
                    return List.of(ownershipError);
                }

                for (File singleSystemFile : extractedSystemFiles) {
                    String serviceId = extractSystemIdFromFileName(singleSystemFile);
                    if (!servicesToImport.contains(serviceId)) {
                        response.add(ImportSystemResult.builder()
                                .id(serviceId)
                                .name(serviceId)
                                .status(ImportSystemStatus.IGNORED)
                                .build());
                        log.info("Service {} ignored as a part of import exclusion list", serviceId);
                        continue;
                    }

                    ImportSystemResult result = importOneSystemInTransaction(singleSystemFile, deployLabel, systemIds, technicalLabels);
                    if (result != null) {
                        response.add(result);
                    }
                }
            } finally {
                deleteFile(exportDirectory);
            }
        } else {
            throw new RuntimeException("Unsupported file extension: " + fileExtension);
        }

        return response;
    }

    @Transactional(readOnly = true)
    public void verifyArchiveApiOwnership(File directory, SystemsCommitRequest request, File instructionsFile) {
        if (request == null || request.getImportMode() == ImportMode.NONE) {
            return;
        }
        List<File> files;
        try {
            files = extractSystemsFromImportDirectory(directory.getAbsolutePath(), SERVICE_YAML_NAME_POSTFIX);
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read service files", e);
        }
        if (files.isEmpty()) {
            return;
        }
        List<ImportInstruction> instructions = instructionsFile.exists()
                ? importInstructionsService.getImportInstructionsForPreview(instructionsFile)
                : importInstructionsService.getAllImportInstructions();
        Set<String> ignored = instructions.stream()
                .filter(instruction -> instruction.getEntityType() == ImportEntityType.SERVICE
                        && instruction.getAction() == ImportInstructionAction.IGNORE)
                .map(ImportInstruction::getId).collect(Collectors.toSet());
        Set<String> included = files.stream().map(ExportImportUtils::extractSystemIdFromFileName)
                .filter(id -> !ignored.contains(id)).collect(Collectors.toSet());
        List<String> selected = request.getImportMode() == ImportMode.FULL ? List.of() : request.getSystemIds();
        var deletions = new SystemModelService.ImportDeletions(
                requestedDeletes(instructions, ImportEntityType.CHAIN),
                requestedDeletes(instructions, ImportEntityType.SPECIFICATION),
                requestedDeletes(instructions, ImportEntityType.SPECIFICATION_GROUP),
                requestedDeletes(instructions, ImportEntityType.SERVICE));
        ImportSystemResult error = validateApiOwnership(files, included, selected, deletions);
        if (error != null) {
            throw new ApiOwnershipException(error.getMessage());
        }
    }

    private static Set<String> requestedDeletes(List<ImportInstruction> instructions, ImportEntityType entityType) {
        return instructions.stream()
                .filter(instruction -> instruction.getEntityType() == entityType && instruction.getAction() == ImportInstructionAction.DELETE)
                .map(ImportInstruction::getId).collect(Collectors.toSet());
    }

    private ImportSystemResult validateApiOwnership(
            List<File> files, Set<String> included, List<String> selected, SystemModelService.ImportDeletions deletions) {
        Map<String, String> archiveOwners = new LinkedHashMap<>();
        Map<String, String> servicesByApi = new HashMap<>();
        for (File file : files) {
            String serviceId = extractSystemIdFromFileName(file);
            if (!included.contains(serviceId) || !CollectionUtils.isEmpty(selected) && !selected.contains(serviceId)) {
                continue;
            }
            try {
                Map<String, String> owners = serviceDeserializer.readApiOwners(file, serviceId);
                owners.forEach((apiId, groupId) -> {
                    String existing = archiveOwners.putIfAbsent(apiId, groupId);
                    if (existing != null) {
                        throw new ApiOwnershipException("API " + apiId + " appears in groups "
                                + existing + " and " + groupId + " in the archive");
                    }
                    servicesByApi.put(apiId, serviceId);
                });
            } catch (UnreadableServiceDocumentException e) {
                // The individual service import reports its read failure.
                log.debug("Cannot check API ownership in " + file.getName(), e);
            } catch (ApiOwnershipException e) {
                return ownershipError(serviceId, e.getMessage());
            }
        }
        return systemModelService.findArchiveOwnershipConflict(archiveOwners, deletions)
                .map(conflict -> ownershipError(servicesByApi.get(conflict.apiId()), conflict.message())).orElse(null);
    }

    private static ImportSystemResult ownershipError(String serviceId, String message) {
        return ImportSystemResult.builder()
                .id(serviceId)
                .name(serviceId)
                .status(ImportSystemStatus.ERROR)
                .message(message)
                .build();
    }

    @Transactional(propagation = NOT_SUPPORTED)
    public ImportSystemsAndInstructionsResult importSystems(
            File importDirectory,
            SystemsCommitRequest systemCommitRequest,
            String importId,
            Set<String> technicalLabels
    ) {
        if (systemCommitRequest.getImportMode() == ImportMode.NONE) {
            return new ImportSystemsAndInstructionsResult();
        }

        List<File> systemsFiles;
        try {
            systemsFiles = extractSystemsFromImportDirectory(importDirectory.getAbsolutePath(), SERVICE_YAML_NAME_POSTFIX);
        } catch (IOException e) {
            throw new RuntimeException("Unexpected error while archive unpacking: " + e.getMessage(), e);
        }

        String deployLabel = systemCommitRequest.getDeployLabel();
        List<String> systemIds = systemCommitRequest.getImportMode() == ImportMode.FULL
                ? Collections.emptyList()
                : systemCommitRequest.getSystemIds();

        IgnoreResult ignoreResult = importInstructionsService.performServiceIgnoreInstructions(
                systemsFiles.stream()
                        .map(ExportImportUtils::extractSystemIdFromFileName)
                        .collect(Collectors.toSet()),
                true
        );
        int total = systemsFiles.size();
        int counter = 0;
        List<ImportSystemResult> response = new ArrayList<>();
        for (File systemFile : systemsFiles) {
            String serviceId = extractSystemIdFromFileName(systemFile);
            if (!ignoreResult.idsToImport().contains(serviceId)) {
                response.add(ImportSystemResult.builder()
                        .id(serviceId)
                        .name(serviceId)
                        .status(ImportSystemStatus.IGNORED)
                        .build());
                log.info("Service {} ignored as a part of import exclusion list", serviceId);
                continue;
            }

            importProgressService.calculateImportStatus(
                    importId, total, counter, ImportSessionService.COMMON_VARIABLES_IMPORT_PERCENTAGE_THRESHOLD, ImportSessionService.SERVICE_IMPORT_PERCENTAGE_THRESHOLD);
            counter++;

            ImportSystemResult result = importOneSystemInTransaction(systemFile, deployLabel, systemIds, technicalLabels);

            if (result != null) {
                response.add(result);
            }
        }

        return new ImportSystemsAndInstructionsResult(response, ignoreResult.importInstructionResults());
    }

    protected ImportSystemResult importOneSystemInTransaction(File mainServiceFile, String deployLabel, List<String> systemIds, Set<String> technicalLabels) {
        ImportSystemResult result;
        Optional<IntegrationSystem> baseSystemOptional = Optional.empty();

        try {
            JsonNode serviceNode = yamlMapper.readTree(mainServiceFile);
            SystemDeserializationResult deserializationResult = getBaseSystemDeserializationResult(serviceNode);
            baseSystemOptional = Optional.ofNullable(deserializationResult.getSystem());

            IntegrationSystem baseSystem = deserializationResult.getSystem();
            if (!CollectionUtils.isEmpty(systemIds) && !systemIds.contains(baseSystem.getId())) {
                return null;
            }

            IntegrationSystem deserializedSystem = serviceDeserializer.deserializeSystem(mainServiceFile);
            deserializationResult.setSystem(deserializedSystem);
            Map<String, byte[]> compiledGrpcLibraries = new HashMap<>();
            Map<String, String> grpcCompilationErrors = new HashMap<>();
            precompileGrpcLibraries(deserializedSystem, compiledGrpcLibraries, grpcCompilationErrors);

            while (true) {
                try {
                    result = saveImportedSystemSynchronized(
                            deserializationResult, deployLabel, technicalLabels, compiledGrpcLibraries, grpcCompilationErrors);
                    break;
                } catch (GrpcCompilationRequired required) {
                    compileGrpcLibraries(baseSystem.getId(), required.models, compiledGrpcLibraries, grpcCompilationErrors);
                    deserializationResult.setSystem(serviceDeserializer.deserializeSystem(mainServiceFile));
                }
            }
        } catch (Exception e) {
            result = ImportSystemResult.builder()
                    .id(baseSystemOptional.map(IntegrationSystem::getId).orElseGet(() ->
                            mainServiceFile.getName() == null ? null : extractSystemIdFromFileName(mainServiceFile)))
                    .name(baseSystemOptional.map(IntegrationSystem::getName).orElse(""))
                    .status(ImportSystemStatus.ERROR)
                    .message(e.getMessage())
                    .build();
            log.warn("Exception when importing system {} ({})", result.getName(), result.getId(), e);
        }

        return result;
    }

    private synchronized ImportSystemResult saveImportedSystemSynchronized(
            SystemDeserializationResult deserializationResult,
            String deployLabel,
            Set<String> technicalLabels,
            Map<String, byte[]> compiledGrpcLibraries,
            Map<String, String> grpcCompilationErrors) {
        return transactionTemplate.execute((status) -> {
            StringBuilder message = new StringBuilder();
            ImportSystemStatus importStatus = enrichAndSaveIntegrationSystem(
                    deserializationResult, deployLabel, technicalLabels, message::append,
                    compiledGrpcLibraries, grpcCompilationErrors);

            return ImportSystemResult.builder()
                    .id(deserializationResult.getSystem().getId())
                    .name(deserializationResult.getSystem().getName())
                    .status(importStatus)
                    .message(message.toString())
                    .build();
        });
    }

    private void precompileGrpcLibraries(
            IntegrationSystem system,
            Map<String, byte[]> compiledLibraries,
            Map<String, String> compilationErrors) {
        if (system.getProtocol() != OperationProtocol.GRPC) {
            return;
        }
        ExistingGrpcModels existing = snapshotExistingGrpcModels(system.getId());
        compileGrpcLibraries(system.getId(), newGrpcModels(system, existing), compiledLibraries, compilationErrors);
    }

    private static List<SystemModel> newGrpcModels(IntegrationSystem system, ExistingGrpcModels existing) {
        return system.getSpecificationGroups().stream().flatMap(group -> {
            Set<String> existingVersions = existing.versionsByGroup().getOrDefault(group.getId(), Set.of());
            return group.getSystemModels().stream().filter(model -> !existing.modelIds().contains(model.getId())
                    && !existingVersions.contains(modelVersion(model)));
        }).toList();
    }

    private void compileGrpcLibraries(
            String serviceId, Collection<SystemModel> models,
            Map<String, byte[]> compiledLibraries, Map<String, String> compilationErrors) {
        for (SystemModel model : models) {
            try {
                compiledLibraries.put(model.getId(),
                        systemModelService.compileGrpcLibrary(model.getId(), model.getSpecificationSources()));
            } catch (Exception exception) {
                compilationErrors.put(model.getId(), formatGrpcCompilationError(serviceId, model.getId(), exception));
            }
        }
    }

    private static void requirePreparedGrpcLibraries(
            Collection<SystemModel> models, Map<String, byte[]> libraries, Map<String, String> compilationErrors) {
        List<SystemModel> missing = models.stream().filter(model -> model.protocol() == OperationProtocol.GRPC
                && !libraries.containsKey(model.getId()) && !compilationErrors.containsKey(model.getId())).toList();
        if (!missing.isEmpty()) {
            throw new GrpcCompilationRequired(missing);
        }
    }

    private static final class GrpcCompilationRequired extends RuntimeException {
        private final List<SystemModel> models;

        private GrpcCompilationRequired(List<SystemModel> models) {
            this.models = models;
        }
    }

    private ExistingGrpcModels snapshotExistingGrpcModels(String systemId) {
        ExistingGrpcModels snapshot = transactionTemplate.execute(
                status -> existingGrpcModels(systemService.getByIdOrNull(systemId)));
        return snapshot == null ? ExistingGrpcModels.EMPTY : snapshot;
    }

    private static ExistingGrpcModels existingGrpcModels(IntegrationSystem system) {
        if (system == null) {
            return ExistingGrpcModels.EMPTY;
        }
        Set<String> modelIds = new HashSet<>();
        Map<String, Set<String>> versionsByGroup = new HashMap<>();
        for (SpecificationGroup group : system.getSpecificationGroups()) {
            Set<String> versions = versionsByGroup.computeIfAbsent(group.getId(), ignored -> new HashSet<>());
            for (SystemModel model : group.getSystemModels()) {
                modelIds.add(model.getId());
                versions.add(modelVersion(model));
            }
        }
        return new ExistingGrpcModels(modelIds, versionsByGroup);
    }

    private record ExistingGrpcModels(Set<String> modelIds, Map<String, Set<String>> versionsByGroup) {
        static final ExistingGrpcModels EMPTY = new ExistingGrpcModels(Set.of(), Map.of());
    }

    private ImportSystemStatus enrichAndSaveIntegrationSystem(
            SystemDeserializationResult deserializationResult,
            String deployLabel,
            Set<String> technicalLabels,
            Consumer<String> messageHandler,
            Map<String, byte[]> compiledGrpcLibraries,
            Map<String, String> grpcCompilationErrors) {
        IntegrationSystem system = deserializationResult.getSystem();
        ImportSystemStatus status;

        checkSpecificationUniqueness(system);

        IntegrationSystem oldSystem = systemService.getByIdOrNull(system.getId());
        replaceSystemTechnicalLabels(system, oldSystem, technicalLabels);

        Collection<SystemModel> newSystemModels = new ArrayList<>();
        if (oldSystem != null) {
            status = ImportSystemStatus.UPDATED;
            Set<String> existingGroupIds = oldSystem.getSpecificationGroups().stream()
                    .map(SpecificationGroup::getId).collect(Collectors.toSet());
            specificationGroupService.lockForImport(system.getSpecificationGroups().stream()
                    .map(SpecificationGroup::getId).filter(existingGroupIds::contains).toList());
            preserveApiProtocol(system, oldSystem);
            if (system.getProtocol() == OperationProtocol.GRPC) {
                requirePreparedGrpcLibraries(newGrpcModels(system, existingGrpcModels(oldSystem)),
                        compiledGrpcLibraries, grpcCompilationErrors);
            }
            newSystemModels.addAll(prepareIntegrationSystemForUpdate(system, oldSystem, deployLabel, messageHandler, technicalLabels));
        } else {
            status = ImportSystemStatus.CREATED;
            if (system.getProtocol() == OperationProtocol.GRPC) {
                requirePreparedGrpcLibraries(newGrpcModels(system, ExistingGrpcModels.EMPTY),
                        compiledGrpcLibraries, grpcCompilationErrors);
            }
            prepareIntegrationSystemForCreate(system, deployLabel, messageHandler);
            system.getSpecificationGroups().stream()
                    .map(SpecificationGroup::getSystemModels)
                    .flatMap(Collection::stream)
                    .forEach(newSystemModels::add);
            importedOperationIds.allocate(newSystemModels);
        }

        touchSystemFields(system);

        StringBuilder compilationErrors = new StringBuilder();
        boolean hasErrors = compileSystemModelLibraries(
                system.getId(),
                newSystemModels,
                compiledGrpcLibraries,
                grpcCompilationErrors,
                (str) -> compilationErrors.append(str).append(" "));
        if (hasErrors) {
            throw new RuntimeException(LIB_COMPILATION_ERROR + compilationErrors);
        }

        if (oldSystem != null) {
            systemService.update(system);
        } else {
            systemService.create(system, true);
        }

        return status;
    }

    private boolean compileSystemModelLibraries(
            String serviceId,
            Collection<SystemModel> models,
            Map<String, byte[]> compiledGrpcLibraries,
            Map<String, String> grpcCompilationErrors,
            Consumer<String> errorHandler) {
        requirePreparedGrpcLibraries(models, compiledGrpcLibraries, grpcCompilationErrors);
        return models.stream()
                .map(model -> {
                    if (grpcCompilationErrors.containsKey(model.getId())) {
                        errorHandler.accept(grpcCompilationErrors.get(model.getId()));
                        return true;
                    }
                    try {
                        if (compiledGrpcLibraries.containsKey(model.getId())) {
                            systemModelService.attachCompiledLibrary(model, compiledGrpcLibraries.get(model.getId()));
                        } else {
                            systemModelService.patchModelWithCompiledLibrary(model);
                        }
                        return false;
                    } catch (Exception exception) {
                        errorHandler.accept(model.protocol() == OperationProtocol.GRPC
                                ? formatGrpcCompilationError(serviceId, model.getId(), exception)
                                : exception.getMessage());
                        return true;
                    }
                })
                .reduce(false, (r1, r2) -> r1 || r2);
    }

    private static String formatGrpcCompilationError(String serviceId, String modelId, Exception exception) {
        String message = "Cannot compile the gRPC library for service " + serviceId
                + ", API version " + modelId
                + ". Check the Protobuf compiler output for the failing source, then retry the import.";
        Throwable detail = exception;
        while (detail.getCause() != null && detail.getCause() != detail) {
            detail = detail.getCause();
        }
        String diagnostic = StringUtils.defaultIfBlank(detail.getMessage(), exception.getMessage());
        return StringUtils.isBlank(diagnostic) ? message : message + " " + diagnostic;
    }

    private void touchSystemFields(IntegrationSystem system) {
        system.getEnvironments().forEach(auditingHandler::markModified);
        system.getSpecificationGroups().forEach(specificationGroup -> {
            auditingHandler.markModified(specificationGroup);
            specificationGroup.getSystemModels().forEach(systemModel -> {
                auditingHandler.markModified(systemModel);
                systemModel.getOperations().forEach(auditingHandler::markModified);
            });
        });
    }

    private void preserveApiProtocol(IntegrationSystem incoming, IntegrationSystem existing) {
        systemService.lockAndRefresh(existing);
        OperationProtocol current = existing.getProtocol();
        OperationProtocol requested = incoming.getProtocol();
        if (current == null || current == requested || existing.getSpecificationGroups().stream()
                .flatMap(group -> group.getSystemModels().stream())
                .noneMatch(SystemModel::isApi)) {
            return;
        }
        if (requested != null) {
            throw new IllegalArgumentException("Service " + existing.getId()
                    + " has APIs using " + current + " and cannot import protocol " + requested);
        }
        incoming.setProtocol(current);
    }

    private Collection<SystemModel> prepareIntegrationSystemForUpdate(
            IntegrationSystem newSystem,
            IntegrationSystem oldSystem,
            String deployLabel,
            Consumer<String> messageHandler,
            Set<String> technicalLabels) {
        if (SINGLE_ENVIRONMENT_SERVICE_TYPES.contains(newSystem.getIntegrationSystemType())) {
            prepareSingleEnvironmentSystemForUpdate(newSystem, oldSystem, messageHandler);
        } else if (IntegrationSystemType.EXTERNAL == newSystem.getIntegrationSystemType()) {
            prepareExternalSystemForUpdate(newSystem, oldSystem, deployLabel, messageHandler);
        }
        mergeNonTechnicalServiceLabels(newSystem, oldSystem);
        return mergeSpecificationGroups(newSystem, oldSystem, messageHandler, technicalLabels);
    }

    private void prepareSingleEnvironmentSystemForUpdate(
            IntegrationSystem newSystem,
            IntegrationSystem oldSystem,
            Consumer<String> messageHandler) {
        if (newSystem.getEnvironments().size() > 1) {
            throw new RuntimeException(String.format("Can't have more than 1 environment on %s system",
                    newSystem.getIntegrationSystemType().name().toLowerCase(Locale.ROOT)));
        }

        Environment environment = newSystem.getEnvironments().isEmpty() ? null : newSystem.getEnvironments().get(0);
        Environment oldEnvironment = oldSystem.getEnvironments().isEmpty() ? null : oldSystem.getEnvironments().get(0);

        if (isEnvironmentAddressChanged(environment, oldEnvironment)) {
            messageHandler.accept(CHAINS_REDEPLOY_NEEDED_MSG);
        }

        mergeEnvironmentForUpdate(newSystem, environment, oldEnvironment);

        changeDiscoveredSourceLabels(newSystem, false);
    }

    private void mergeEnvironmentForUpdate(IntegrationSystem newSystem, Environment environment, Environment oldEnvironment) {
        if (environment == null && oldEnvironment != null) {
            environmentService.deleteEnvironment(newSystem.getId(), oldEnvironment.getId());
        } else if (environment != null && oldEnvironment != null) {
            checkEnvironmentEquality(environment, oldEnvironment);
            environment.setId(oldEnvironment.getId());
        } else if (environment != null && oldEnvironment == null) {
            markChainAsUnsaved(environment);
        }
    }

    private void prepareExternalSystemForUpdate(
            IntegrationSystem newSystem,
            IntegrationSystem oldSystem,
            String deployLabel,
            Consumer<String> messageHandler) {
        removeDuplicateLabels(newSystem, oldSystem);
        mergeEnvironmentsById(newSystem, oldSystem);

        setActiveEnvironmentId(newSystem, oldSystem, deployLabel, messageHandler);
        checkActiveEnvironmentEquality(newSystem, oldSystem);
    }

    private void mergeNonTechnicalServiceLabels(IntegrationSystem newSystem, IntegrationSystem oldSystem) {
        if (CollectionUtils.isEmpty(oldSystem.getLabels())) {
            return;
        }
        if (CollectionUtils.isEmpty(newSystem.getLabels())) {
            newSystem.setLabels(oldSystem.getLabels());
            return;
        }
        Set<String> existingLabelNames = oldSystem.getLabels().stream().filter(l -> !l.isTechnical()).map(AbstractLabel::getName).collect(Collectors.toSet());
        newSystem.getLabels().removeIf(l -> !l.isTechnical() && existingLabelNames.contains(l.getName()));
        newSystem.addLabels(oldSystem.getLabels().stream().filter(l -> !l.isTechnical()).collect(Collectors.toSet()));
    }

    private void replaceSystemTechnicalLabels(IntegrationSystem newSystem, IntegrationSystem oldSystem, Set<String> technicalLabels) {
        if (!CollectionUtils.isEmpty(technicalLabels)) {
            // Add technical labels from current system that are match name
            if (oldSystem != null) {
                newSystem.getLabels().addAll(oldSystem.getLabels().stream().filter(l -> l.isTechnical() && technicalLabels.contains(l.getName())).toList());
            }

            Set<String> technicalLabelsToAdd = technicalLabels.stream().filter(labelName -> newSystem.getLabels().stream().filter(AbstractLabel::isTechnical).noneMatch(l -> l.getName().equals(labelName))).collect(Collectors.toSet());
            technicalLabelsToAdd.forEach(labelName -> newSystem.addLabel(new IntegrationSystemLabel(labelName, newSystem, true)));
        }
        newSystem.getSpecificationGroups().forEach(group -> replaceSpecificationGroupTechnicalLabels(group, technicalLabels));
    }

    private void replaceSpecificationGroupTechnicalLabels(SpecificationGroup specificationGroup, Set<String> technicalLabels) {
        if (!CollectionUtils.isEmpty(technicalLabels)) {
            // Remove absent labels from db
            specificationGroup.getLabels().removeIf(label -> label.isTechnical() && !technicalLabels.contains(label.getName()));
            // Add to database only missing labels
            Set<String> currentSystemTechnicalLabels = specificationGroup.getLabels().stream().filter(AbstractLabel::isTechnical).map(AbstractLabel::getName).collect(Collectors.toSet());
            Set<String> technicalLabelsToAdd = technicalLabels.stream().filter(labelName -> !currentSystemTechnicalLabels.contains(labelName)).collect(Collectors.toSet());

            technicalLabelsToAdd.forEach(labelName -> specificationGroup.addLabel(new SpecificationGroupLabel(labelName, specificationGroup, true)));
        } else {
            specificationGroup.getLabels().removeIf(SpecificationGroupLabel::isTechnical);
        }
        specificationGroup.getSystemModels().forEach(systemModel -> replaceSpecificationTechnicalLabels(systemModel, technicalLabels));
    }

    private void replaceSpecificationTechnicalLabels(SystemModel systemModel, Set<String> technicalLabels) {
        if (!CollectionUtils.isEmpty(technicalLabels)) {
            // Remove absent labels from db
            systemModel.getLabels().removeIf(label -> label.isTechnical() && !technicalLabels.contains(label.getName()));
            // Add to database only missing labels
            Set<String> currentSystemTechnicalLabels = systemModel.getLabels().stream().filter(AbstractLabel::isTechnical).map(AbstractLabel::getName).collect(Collectors.toSet());
            Set<String> technicalLabelsToAdd = technicalLabels.stream().filter(labelName -> !currentSystemTechnicalLabels.contains(labelName)).collect(Collectors.toSet());

            technicalLabelsToAdd.forEach(labelName -> systemModel.addLabel(new SystemModelLabel(labelName, systemModel, true)));
        } else {
            systemModel.getLabels().removeIf(SystemModelLabel::isTechnical);
        }
    }

    private Collection<SystemModel> mergeSpecificationGroups(
            IntegrationSystem newSystem,
            IntegrationSystem oldSystem,
            Consumer<String> messageHandler,
            Set<String> technicalLabels) {
        Collection<SystemModel> addedNewModels = new ArrayList<>();
        Map<SystemModel, SpecificationGroup> modelsToAttach = new LinkedHashMap<>();

        Map<String, SystemModel> oldModelsIdFlatMap = new HashMap<>();
        Map<String, SpecificationGroup> oldSpecGroupsIdMap = new HashMap<>(oldSystem.getSpecificationGroups().size());
        Map<String, SpecificationGroup> oldSpecGroupsNameMap = new HashMap<>(oldSystem.getSpecificationGroups().size());
        for (SpecificationGroup oldGroup : oldSystem.getSpecificationGroups()) {
            oldModelsIdFlatMap.putAll(oldGroup.getSystemModels().stream().collect(Collectors.toMap(SystemModel::getId, Function.identity())));
            oldSpecGroupsIdMap.put(oldGroup.getId(), oldGroup);
            oldSpecGroupsNameMap.put(oldGroup.getName(), oldGroup);
        }

        for (Iterator<SpecificationGroup> newSpecGroupIterator = newSystem.getSpecificationGroups().iterator(); newSpecGroupIterator.hasNext(); ) {
            SpecificationGroup newSpecGroup = newSpecGroupIterator.next();
            SpecificationGroup sameOldSpecGroup = oldSpecGroupsIdMap.get(newSpecGroup.getId());
            if (sameOldSpecGroup == null && oldSpecGroupsNameMap.containsKey(newSpecGroup.getName())) {
                addSuffixToSpecificationGroupName(newSpecGroup, oldSystem, newSystem);
            }

            // spec id must be unique in a system
            newSpecGroup.getSystemModels().removeIf(spec -> {
                SystemModel existing = oldModelsIdFlatMap.get(spec.getId());
                if (existing == null) {
                    return false;
                }
                if (oldSystem.getProtocol() == OperationProtocol.SOAP
                        && sameOldSpecGroup == existing.getSpecificationGroup() && restoreMissingWsdlSources(existing, spec)) {
                    messageHandler.accept("Restored missing WSDL sources for API version '" + spec.getId() + "'. ");
                } else {
                    messageHandler.accept(SPECIFICATION_EXISTS_BY_ID_ERROR_MESSAGE_START + spec.getId()
                                          + SPECIFICATION_EXISTS_ERROR_MESSAGE_END + "It already exists in this service. ");
                }
                addUniqueSpecificationLabels(existing, spec.getLabels());
                return true;
            });

            // if group already exists
            if (sameOldSpecGroup != null) {
                Map<String, SystemModel> oldVersions = sameOldSpecGroup.getSystemModels().stream().collect(Collectors.toMap(
                        SystemExportImportService::modelVersion, Function.identity(), (first, second) -> first));
                for (SystemModel newSpecGroupModel : newSpecGroup.getSystemModels()) {
                    String version = modelVersion(newSpecGroupModel);
                    SystemModel existing = oldVersions.get(version);
                    if (existing != null) {
                        addUniqueSpecificationLabels(existing, newSpecGroupModel.getLabels());
                        // compare sources for a warning message
                        String warnMessage = newSpecGroupModel.isSourcesEquals(existing.getSpecificationSources(), false)
                                ? ("It already exists in specification group '" + sameOldSpecGroup.getName() + "'. ")
                                : ("Specification with same version and different file(s) content already exists. ");
                        messageHandler.accept(SPECIFICATION_EXISTS_ERROR_MESSAGE_START + version
                                              + "' from group '" + newSpecGroupModel.getSpecificationGroup().getName()
                                              + SPECIFICATION_EXISTS_ERROR_MESSAGE_END + warnMessage);
                    } else {
                        addedNewModels.add(newSpecGroupModel);
                        modelsToAttach.put(newSpecGroupModel, sameOldSpecGroup);
                    }
                }
                replaceSpecificationGroupTechnicalLabels(sameOldSpecGroup, technicalLabels);
                addUniqueSpecificationGroupLabels(sameOldSpecGroup, newSpecGroup.getLabels());
                newSpecGroupIterator.remove();

            } else {
                addedNewModels.addAll(newSpecGroup.getSystemModels());
            }
        }
        importedOperationIds.allocate(addedNewModels);
        modelsToAttach.forEach((model, group) -> group.addSystemModel(model));
        return addedNewModels;
    }

    private boolean restoreMissingWsdlSources(SystemModel existing, SystemModel incoming) {
        List<SpecificationSource> originals = existing.getSpecificationSources();
        List<SpecificationSource> supplied = incoming.getSpecificationSources();
        if (!existing.isApi() || !incoming.isApi() || originals.size() != supplied.size()
                || originals.stream().noneMatch(source -> source.getSource() == null)
                || supplied.stream().anyMatch(source -> source.getSource() == null)) {
            return false;
        }
        Map<String, SpecificationSource> byId = new HashMap<>();
        for (SpecificationSource source : supplied) {
            if (byId.putIfAbsent(source.getId(), source) != null) {
                return false;
            }
        }
        if (originals.stream().anyMatch(original -> !canRestoreSource(original, byId.get(original.getId())))) {
            return false;
        }
        Map<String, Operation> operations = incoming.getOperations().stream()
                .collect(Collectors.toMap(Operation::getId, Function.identity()));
        if (existing.getOperations().size() != operations.size() || existing.getOperations().stream().anyMatch(operation -> {
            Operation candidate = operations.get(operation.getId());
            return candidate == null || !Objects.equals(operation.getName(), candidate.getName())
                    || !Objects.equals(operation.getMethod(), candidate.getMethod())
                    || !Objects.equals(operation.getPath(), candidate.getPath())
                    || !Objects.equals(operation.getSpecification(), candidate.getSpecification());
        })) {
            return false;
        }
        verifyRestoredWsdlSources(existing, supplied);
        for (SpecificationSource original : originals) {
            if (original.getSource() == null) {
                original.setSource(byId.get(original.getId()).getSource());
                auditingHandler.markModified(original);
            }
        }
        auditingHandler.markModified(existing);
        return true;
    }

    private void verifyRestoredWsdlSources(SystemModel existing, List<SpecificationSource> supplied) {
        var locators = schemaExtractor.readWsdlOperationLocators(supplied);
        for (Operation operation : existing.getOperations()) {
            if (WsdlSpecificationParser.findUniqueBinding(
                    locators.getOrDefault(operation.getName(), List.of()), operation.getSpecification()) == null) {
                throw new ApiOwnershipException("Cannot restore WSDL sources for API '" + existing.getId()
                        + "'. Check the saved WSDL locator for operation '" + operation.getId() + "' and retry.");
            }
        }
    }

    private static boolean canRestoreSource(SpecificationSource original, SpecificationSource replacement) {
        return replacement != null && Objects.equals(original.getName(), replacement.getName())
                && Objects.equals(original.getArchiveFilePath(), replacement.getArchiveFilePath())
                && original.isMainSource() == replacement.isMainSource()
                && (original.getSource() == null || original.getSource().equals(replacement.getSource()));
    }

    private void addUniqueSpecificationLabels(SystemModel specification, Set<SystemModelLabel> newLabels) {
        if (CollectionUtils.isEmpty(newLabels)) {
            return;
        }
        if (CollectionUtils.isEmpty(specification.getLabels())) {
            specification.setLabels(new HashSet<>());
        }
        Set<String> existingLabelNames = specification.getLabels().stream().filter(l -> !l.isTechnical()).map(AbstractLabel::getName).collect(Collectors.toSet());
        newLabels = new HashSet<>(newLabels);
        newLabels.removeIf(l -> l.isTechnical() || existingLabelNames.contains(l.getName()));
        specification.addLabels(newLabels);
    }

    private void addUniqueSpecificationGroupLabels(SpecificationGroup specGroup, Set<SpecificationGroupLabel> newLabels) {
        if (CollectionUtils.isEmpty(newLabels)) {
            return;
        }
        if (CollectionUtils.isEmpty(specGroup.getLabels())) {
            specGroup.setLabels(new HashSet<>());
        }
        Set<String> existingLabelNames = specGroup.getLabels().stream().filter(l -> !l.isTechnical()).map(AbstractLabel::getName).collect(Collectors.toSet());
        newLabels = new HashSet<>(newLabels);
        newLabels.removeIf(l -> l.isTechnical() || existingLabelNames.contains(l.getName()));
        specGroup.addLabels(newLabels);
    }

    private void addSuffixToSpecificationGroupName(
            SpecificationGroup group,
            IntegrationSystem oldSystem,
            IntegrationSystem newSystem
    ) {
        int counter = 0;
        String name = null;
        Set<String> existingNames = Stream.of(oldSystem, newSystem)
                .map(IntegrationSystem::getSpecificationGroups)
                .flatMap(Collection::stream)
                .map(SpecificationGroup::getName)
                .collect(Collectors.toSet());
        while (isNull(name) || existingNames.contains(name)) {
            counter++;
            name = String.format("%s (%d)", group.getName(), counter);
        }
        group.setName(name);
    }

    private void mergeEnvironmentsById(IntegrationSystem system, IntegrationSystem oldSystem) {
        List<Environment> environments = system.getEnvironments();
        for (Environment oldEnv : oldSystem.getEnvironments()) {
            if (environments.stream().noneMatch(newEnv -> newEnv.getId().equals(oldEnv.getId()))) {
                environments.add(oldEnv);
            }
        }
    }

    private void changeDiscoveredSourceLabels(IntegrationSystem system, boolean isNewSystem) {
        for (SpecificationGroup specificationGroup : system.getSpecificationGroups()) {
            for (SystemModel systemModel : specificationGroup.getSystemModels()) {
                SystemModelSource modelSourceType = systemModel.getSource();
                if (modelSourceType == null
                    || (SystemModelSource.DISCOVERED.equals(modelSourceType)
                        && isNotDiscoveredOnThisEnvironment(systemModel, isNewSystem))) {
                    systemModel.setSource(SystemModelSource.MANUAL);
                }
            }
        }
    }

    private boolean isNotDiscoveredOnThisEnvironment(SystemModel systemModel, boolean isNewSystem) {
        return isNewSystem || systemModelService.getSystemModelOrElseNull(systemModel.getId()) == null;
    }

    private boolean isEnvironmentAddressChanged(Environment environment, Environment oldEnvironment) {
        String environmentAddress = environment == null ? "" : StringUtils.defaultString(environment.getAddress());
        String oldEnvironmentAddress = oldEnvironment == null ? "" : StringUtils.defaultString(oldEnvironment.getAddress());
        return !environmentAddress.equals(oldEnvironmentAddress);
    }

    private void checkActiveEnvironmentEquality(IntegrationSystem system, IntegrationSystem oldSystem) {
        String currentActiveEnv = system.getActiveEnvironmentId();
        String oldActiveEnv = oldSystem.getActiveEnvironmentId();

        Environment currentEnv = findEnvironment(system, currentActiveEnv);
        Environment oldEnv = findEnvironment(oldSystem, oldActiveEnv);

        if (currentEnv != null && oldEnv != null) {
            checkEnvironmentEquality(currentEnv, oldEnv);
        }
    }

    private Environment findEnvironment(IntegrationSystem system, String envId) {
        return system.getEnvironments().stream()
                .filter(e -> Objects.equals(e.getId(), envId))
                .findFirst()
                .orElse(null);
    }

    private void checkEnvironmentEquality(Environment newEnvironment, Environment oldEnvironment) {
        if (!oldEnvironment.equals(newEnvironment)) {
            markChainAsUnsaved(newEnvironment);
        }
    }

    private void markChainAsUnsaved(Environment environment) {
        List<Chain> chains = elementHelperService.findChainBySystemId(environment.getSystem().getId());
        chains.forEach(chainService::markChainAsUnsaved);
    }

    private void removeDuplicateLabels(IntegrationSystem system, IntegrationSystem oldSystem) {
        List<Environment> updatedEnvironments = system.getEnvironments();
        for (Environment oldEnvironment : oldSystem.getEnvironments()) {
            if (updatedEnvironments.stream().noneMatch(e -> e.getId().equals(oldEnvironment.getId()))) {
                oldEnvironment.getLabels()
                        .removeIf(label -> updatedEnvironments.stream().anyMatch(e -> e.getLabels().contains(label)));
            }
        }
    }

    private void checkSpecificationUniqueness(IntegrationSystem system) {
        // check specification groups
        if (isNotUniqueByName(system.getSpecificationGroups())) {
            throw new DuplicateKeyException("Specification group with not unique name found");
        }

        // check specifications
        for (SpecificationGroup specificationGroup : system.getSpecificationGroups()) {
            List<SystemModel> models = specificationGroup.getSystemModels();
            if (models.stream().map(SystemExportImportService::modelVersion).distinct().count() != models.size()) {
                throw new DuplicateKeyException("Specification with not unique version found in specification group " + specificationGroup.getName());
            }
        }

        specificationGroupService.checkSpecificationGroupUniqueness(system);
        systemModelService.checkSystemModelUniqueness(system);
    }

    private static String modelVersion(SystemModel model) {
        return StringUtils.defaultIfBlank(model.getVersion(), model.getName());
    }

    private boolean isNotUniqueByName(List<? extends AbstractSystemEntity> entities) {
        if (CollectionUtils.isEmpty(entities)) {
            return false;
        }
        return entities.size() != entities.stream()
                .map(AbstractSystemEntity::getName)
                .collect(Collectors.toSet())
                .size();
    }

    private void prepareIntegrationSystemForCreate(IntegrationSystem system, String deployLabel, Consumer<String> messageHandler) {
        changeDiscoveredSourceLabels(system, true);
        setActiveEnvironmentId(system, deployLabel, messageHandler);
    }

    private void setActiveEnvironmentId(IntegrationSystem system, String deployLabel, Consumer<String> messageHandler) {
        setActiveEnvironmentId(system, null, deployLabel, messageHandler);
    }

    @SuppressWarnings("checkstyle:EmptyCatchBlock")
    private void setActiveEnvironmentId(IntegrationSystem system, IntegrationSystem oldSystem, String deployLabelString, Consumer<String> messageHandler) {
        String environmentIdToActivate = null;
        try {
            if (!StringUtils.isBlank(deployLabelString)) {
                EnvironmentLabel labelToActivate = EnvironmentLabel.valueOf(deployLabelString.toUpperCase());
                environmentIdToActivate = system.getEnvironments().stream()
                        .filter(env -> env.getLabels().stream().anyMatch(l -> l.equals(labelToActivate)))
                        .map(Environment::getId).findAny().orElse(null);

            }
        } catch (IllegalArgumentException ignored) {
        }

        if (!StringUtils.isBlank(environmentIdToActivate)) {
            system.setActiveEnvironmentId(environmentIdToActivate);
        } else if (oldSystem != null && !StringUtils.isBlank(oldSystem.getActiveEnvironmentId())) {
            system.setActiveEnvironmentId(oldSystem.getActiveEnvironmentId());
        }
    }

    protected SystemDeserializationResult getBaseSystemDeserializationResult(JsonNode serviceNode) throws JsonProcessingException {
        SystemDeserializationResult result = new SystemDeserializationResult();

        String systemId = Optional.ofNullable(serviceNode.get("id")).map(JsonNode::asText)
                .orElseThrow(() -> new RuntimeException("Missing id field in system file"));
        String systemName = Optional.ofNullable(serviceNode.get("name")).map(JsonNode::asText).orElse("");

        Timestamp modifiedWhen = Optional.ofNullable(serviceNode.get("context"))
                .map(node -> node.get("modifiedWhen"))
                .or(() -> Optional.ofNullable(serviceNode.get("modifiedWhen")))
                .map(JsonNode::asLong)
                .map(Timestamp::new)
                .orElse(null);

        IntegrationSystem baseSystem = new IntegrationSystem();
        baseSystem.setId(systemId);
        baseSystem.setName(systemName);
        baseSystem.setModifiedWhen(modifiedWhen);

        result.setSystem(baseSystem);

        return result;
    }

    public void logSystemExportImport(IntegrationSystem system, String archiveName, LogOperation operation) {
        actionLogger.logAction(ActionLog.builder()
                .entityType(system != null ? EntityType.getSystemType(system) : EntityType.SERVICES)
                .entityId(system != null ? system.getId() : null)
                .entityName(system != null ? system.getName() : archiveName)
                .operation(operation)
                .build());
    }
}
