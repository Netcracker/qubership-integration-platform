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

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.ImportChain;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.io.model.exportimport.MetaInfoExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.*;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainCommitRequestAction;
import org.qubership.integration.platform.io.readers.chain.ChainModelMapper;
import org.qubership.integration.platform.io.readers.chain.ChainReader;
import org.qubership.integration.platform.io.readers.chain.DirectoryPropertyFileSource;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.ImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.MigrationException;
import org.qubership.integration.platform.io.readers.migrations.chain.ChainImportFileMigration;
import org.qubership.integration.platform.io.readers.migrations.common.GroupPathUtils;
import org.qubership.integration.platform.runtime.catalog.cr.BulkDeploymentService;
import org.qubership.integration.platform.runtime.catalog.cr.rest.v1.dto.DeployMode;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.*;
import org.qubership.integration.platform.runtime.catalog.model.domains.DomainType;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.*;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ChainImportInstructionsConfig;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ChainsIgnoreOverrideResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionAction;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.*;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.SwimlaneChainElement;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.deployment.bulk.BulkDeploymentResponse;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.deployment.bulk.BulkDeploymentStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.chain.ImportChainPreviewDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.chain.ImportEntityStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.engine.ImportDomainDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.remoteimport.ChainCommitRequest;
import org.qubership.integration.platform.runtime.catalog.service.*;
import org.qubership.integration.platform.runtime.catalog.service.difference.ChainDifferenceRequest;
import org.qubership.integration.platform.runtime.catalog.service.difference.ChainDifferenceService;
import org.qubership.integration.platform.runtime.catalog.service.difference.EntityDifferenceResult;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.chain.ChainExternalEntityMapper;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.runtime.catalog.util.ChainUtils;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.File;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.stream.Collectors.*;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.*;
import static org.qubership.integration.platform.library.constants.CamelOptions.CONTEXT_SYSTEM_ID;
import static org.qubership.integration.platform.library.constants.CamelOptions.SYSTEM_ID;

@Slf4j
@Service
public class ChainImportService {

    private static final String CHAINS_HASH_MATCHED_LOG_MESSAGE = "Chain {} fully matched by hash with its existing copy on the instance, hence skipped.";

    private final YAMLMapper yamlMapper;
    private final TransactionTemplate transactionTemplate;
    private final ChainService chainService;
    private final ChainFinderService chainFinderService;
    private final FolderService folderService;
    private final SnapshotService snapshotService;
    private final ChainExternalEntityMapper chainExternalEntityMapper;
    private final ImportSessionService importProgressService;
    private final ActionsLogService actionsLogService;
    private final DependencyService dependencyService;
    private final ElementService elementService;
    private final ChainDifferenceService chainDifferenceService;
    private final ImportInstructionsService importInstructionsService;
    private final FileMigrationService fileMigrationService;
    private final Collection<ChainImportFileMigration> chainImportFileMigrations;
    private final ChainModelMapper chainModelMapper;
    private final ChainReader chainReader;
    private final BulkDeploymentService bulkDeploymentService;
    private final ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Value("${cip.build.artifact-descriptor-version}")
    private String artifactDescriptorVersion;

    @Value("${cip.import.update-masked-fields-in-consul:true}")
    private boolean updateMaskedFieldsInConsul;

    @Autowired
    public ChainImportService(
            YAMLMapper yamlMapper,
            TransactionTemplate transactionTemplate,
            ChainService chainService,
            ChainFinderService chainFinderService,
            FolderService folderService,
            SnapshotService snapshotService,
            ChainExternalEntityMapper chainExternalEntityMapper,
            ImportSessionService importProgressService,
            ActionsLogService actionsLogService,
            DependencyService dependencyService,
            ElementService elementService,
            ChainDifferenceService chainDifferenceService,
            ImportInstructionsService importInstructionsService,
            FileMigrationService fileMigrationService,
            Collection<ChainImportFileMigration> chainImportFileMigrations,
            ChainModelMapper chainModelMapper,
            ChainReader chainReader,
            BulkDeploymentService bulkDeploymentService,
            ChainRuntimeConfigurationService chainRuntimeConfigurationService
    ) {
        this.yamlMapper = yamlMapper;
        this.transactionTemplate = transactionTemplate;
        this.chainService = chainService;
        this.chainFinderService = chainFinderService;
        this.folderService = folderService;
        this.snapshotService = snapshotService;
        this.chainExternalEntityMapper = chainExternalEntityMapper;
        this.importProgressService = importProgressService;
        this.actionsLogService = actionsLogService;
        this.dependencyService = dependencyService;
        this.elementService = elementService;
        this.chainDifferenceService = chainDifferenceService;
        this.importInstructionsService = importInstructionsService;
        this.fileMigrationService = fileMigrationService;
        this.chainImportFileMigrations = chainImportFileMigrations;
        this.chainModelMapper = chainModelMapper;
        this.chainReader = chainReader;
        this.bulkDeploymentService = bulkDeploymentService;
        this.chainRuntimeConfigurationService = chainRuntimeConfigurationService;
    }

    public List<ImportChainPreviewDTO> getChainsImportPreview(File importDirectory, ChainImportInstructionsConfig instructionsConfig) {
        File[] chainDirs = new File(importDirectory + File.separator + CHAINS_ARCH_PARENT_DIR)
                .listFiles(File::isDirectory);

        if (ArrayUtils.isEmpty(chainDirs)) {
            return Collections.emptyList();
        }

        List<ImportChainPreviewDTO> importChainPreviewDTOS = new ArrayList<>();
        for (File chainDir : chainDirs) {
            importChainPreviewDTOS.add(restoreChainsFromDirForPreview(chainDir, instructionsConfig));
        }

        return importChainPreviewDTOS;
    }

    public EntityDifferenceResult compareChains(File importDirectory, ChainDifferenceRequest diffRequest) {
        Chain rightChain = extractChain(importDirectory, diffRequest.getRightChainId());

        if (diffRequest.getLeftSnapshotId() == null) {
            return chainDifferenceService.findChainsDifferences(
                    chainFinderService.tryFindById(diffRequest.getLeftChainId())
                            .orElseThrow(() -> new ComparisonEntityNotFoundException("Can't find chain with id: " + diffRequest.getLeftChainId())),
                    rightChain
            );
        }
        return chainDifferenceService.findChainsDifferences(
                snapshotService.tryFindById(diffRequest.getLeftSnapshotId())
                        .orElseThrow(() -> new ComparisonEntityNotFoundException("Can't find snapshot with id: " + diffRequest.getLeftSnapshotId())),
                rightChain
        );
    }

    public Chain extractChain(File importDirectory, String chainId) {
        File[] chainDirs = new File(importDirectory + File.separator + CHAINS_ARCH_PARENT_DIR)
            .listFiles(File::isDirectory);

        if (ArrayUtils.isEmpty(chainDirs)) {
            throw new ChainDifferenceClientException("Imported chain directory not found");
        }
        File chainDir = Optional.ofNullable(chainDirs)
            .map(Stream::of)
            .flatMap(dirsStream -> dirsStream
                .filter(dir -> StringUtils.equals(dir.getName(), chainId))
                .findFirst())
            .orElseThrow(() -> new ChainDifferenceClientException(
                "Chain with id " + chainId + " not found in the archive"));
        try {
            ImportChain importChain = chainReader.read(chainDir);
            return chainExternalEntityMapper.toInternalEntity(ChainExternalMapperEntity.builder()
                .importChain(importChain)
                .build());
        } catch (Exception e) {
            throw new ChainDifferenceException("Exception while extracting chain " + chainId, e);
        }
    }

    public ImportChainsAndInstructionsResult importChains(
            File importDirectory,
            List<ChainCommitRequest> commitRequests,
            String importId,
            Set<String> technicalLabels,
            boolean validateByHash
    ) {
        RestoredChains restored = restoreChainsFromDir(importDirectory, commitRequests, importId, technicalLabels, validateByHash);
        makeDeployActions(restored.chainResults(), commitRequests, restored.instructions().chainsToImport(), importId, technicalLabels);

        return new ImportChainsAndInstructionsResult(restored.chainResults(), restored.instructions().chainImportInstructionResults());
    }

    private record RestoredChains(List<ImportChainResult> chainResults, ChainsIgnoreOverrideResult instructions) {
    }

    private ImportChainPreviewDTO restoreChainsFromDirForPreview(File chainDir, ChainImportInstructionsConfig importInstructionsConfig) {
        ImportChainPreviewDTO importChainPreview;

        try {
            File chainYAMLFile = getChainYAMLFile(chainDir);
            String chainYaml = migrateToActualFileVersion(Files.readString(chainYAMLFile.toPath()));
            ChainExternalEntity chainExternalEntity = yamlMapper.readValue(chainYaml, ChainExternalEntity.class);
            Set<String> usedSystemIds = new HashSet<>();
            collectUsedSystemIds(chainExternalEntity.getContent().getElements(), usedSystemIds);
            Boolean chainExists = chainService.exists(chainExternalEntity.getId());
            ImportInstructionAction instructionAction = null;
            if (importInstructionsConfig.getIgnore().contains(chainExternalEntity.getId())) {
                instructionAction = ImportInstructionAction.IGNORE;
            } else if (importInstructionsConfig.getOverride().stream().anyMatch(override -> chainExternalEntity.getId().equals(override.getId()))) {
                instructionAction = ImportInstructionAction.OVERRIDE;
            }

            importChainPreview = ImportChainPreviewDTO.builder()
                    .id(chainExternalEntity.getId())
                    .name(chainExternalEntity.getName())
                    .usedSystems(usedSystemIds)
                    .deployments(chainExternalEntity.getContent().getDeployments())
                    .deployAction(chainExternalEntity.getContent().getDeployAction())
                    .instructionAction(instructionAction)
                    .exists(chainExists)
                    .build();
        } catch (ChainImportException e) {
            log.warn("Error while chain import: ", e);
            importChainPreview = new ImportChainPreviewDTO();
            importChainPreview.setId(e.getChainId());
            importChainPreview.setName(e.getChainName());
            importChainPreview.setErrorMessage(e.getMessage());
        } catch (Exception e) {
            log.warn("Exception while chain import: ", e);
            importChainPreview = new ImportChainPreviewDTO();
            importChainPreview.setErrorMessage("Exception while chain import: " + e.getMessage());
        }

        return importChainPreview;
    }

    private void collectUsedSystemIds(List<ChainElementExternalEntity> elementExternalEntities, Set<String> usedSystemIds) {
        for (ChainElementExternalEntity elementExternalEntity : elementExternalEntities) {
            if (CollectionUtils.isNotEmpty(elementExternalEntity.getChildren())) {
                collectUsedSystemIds(elementExternalEntity.getChildren(), usedSystemIds);
            }

            String integrationSystemId = (String) elementExternalEntity.getProperties().get(SYSTEM_ID);
            String contextSystemId = (String) elementExternalEntity.getProperties().get(CONTEXT_SYSTEM_ID);
            if (integrationSystemId != null) {
                usedSystemIds.add(integrationSystemId);
            }
            if (contextSystemId != null) {
                usedSystemIds.add(contextSystemId);
            }
        }
    }

    private RestoredChains restoreChainsFromDir(
            File importDirectory,
            List<ChainCommitRequest> commitRequests,
            String importId,
            Set<String> technicalLabels,
            boolean validateByHash
    ) {
        List<ImportChainResult> importChainResults = new ArrayList<>();

        importDirectory = new File(importDirectory, CHAINS_ARCH_PARENT_DIR);
        File[] chainFilesDirectories = importDirectory.listFiles(File::isDirectory);
        if (chainFilesDirectories == null) {
            return new RestoredChains(importChainResults, new ChainsIgnoreOverrideResult(null, null, null));
        }

        // The directory name is arbitrary, so the chain's id comes from its YAML file
        Map<File, ChainExternalEntity> chains = new LinkedHashMap<>();
        for (File chainFilesDir : chainFilesDirectories) {
            try {
                chains.put(chainFilesDir, readChain(chainFilesDir));
            } catch (Exception e) {
                importChainResults.add(chainErrorResult(e, null));
            }
        }

        Set<String> chainIdsToCommit = chains.values().stream()
                .map(ChainExternalEntity::getId)
                .filter(chainId -> shouldCommitChain(commitRequests, chainId))
                .collect(Collectors.toSet());
        ChainsIgnoreOverrideResult chainsIgnoreOverrideResult = importInstructionsService
                .performChainIgnoreOverrideInstructions(chainIdsToCommit);
        Map<String, ChainCommitRequestAction> chainsToImport = chainsIgnoreOverrideResult.chainsToImport();
        Map<String, String> overridesMapping = chainsIgnoreOverrideResult.overridesMapping();
        int total = chainFilesDirectories.length;
        int counter = 0;
        for (Map.Entry<File, ChainExternalEntity> chain : chains.entrySet()) {
            String chainId = chain.getValue().getId();
            if (!chainIdsToCommit.contains(chainId)) {
                continue;
            }
            if (!chainsToImport.containsKey(chainId)) {
                importChainResults.add(ImportChainResult.builder()
                        .id(chainId)
                        .status(ImportEntityStatus.IGNORED)
                        .deployAction(ChainCommitRequestAction.NONE)
                        .build());
                log.info("Chain {} ignored as a part of import instructions list", chainId);
                continue;
            }

            Pair<String, String> overridesPair = overridesMapping.entrySet().stream()
                    .filter(pair -> chainId.equals(pair.getKey()) || chainId.equals(pair.getValue()))
                    .findFirst()
                    .map(pair -> Pair.of(pair.getKey(), pair.getValue()))
                    .orElse(null);

            importProgressService.calculateImportStatus(
                    importId, total, counter, ImportSessionService.SERVICE_IMPORT_PERCENTAGE_THRESHOLD, ImportSessionService.CHAIN_IMPORT_PERCENTAGE_THRESHOLD);
            counter++;

            importChainResults.add(restoreOneChainFromDir(
                    chain.getKey(), chain.getValue(), technicalLabels, overridesPair, validateByHash));
        }

        return new RestoredChains(importChainResults, chainsIgnoreOverrideResult);
    }

    private ChainExternalEntity readChain(File chainFilesDir) throws Exception {
        String chainYAML = Files.readString(getChainYAMLFile(chainFilesDir).toPath());
        return yamlMapper.readValue(migrateToActualFileVersion(chainYAML), ChainExternalEntity.class);
    }

    private ImportChainResult restoreOneChainFromDir(
            File chainFilesDir,
            ChainExternalEntity chainExternalEntity,
            Set<String> technicalLabels,
            Pair<String, String> overridesPair,
            boolean validateByHash
    ) {
        try {
            String chainId = chainExternalEntity.getId();
            String externalHash = ChainUtils.getChainFilesHash(chainFilesDir, artifactDescriptorVersion);

            if (validateByHash && isSameHash(chainId, externalHash)) {
                log.info(CHAINS_HASH_MATCHED_LOG_MESSAGE, chainId);
                ImportChainResult importChainResult = new ImportChainResult();
                importChainResult.setId(chainId);
                importChainResult.setName(chainExternalEntity.getName());
                importChainResult.setStatus(ImportEntityStatus.SKIPPED);
                return importChainResult;
            }

            if (overridesPair != null) {
                technicalLabels = technicalLabels != null ? new HashSet<>(technicalLabels) : new HashSet<>();
                if (chainId.equals(overridesPair.getKey())) {
                    chainExternalEntity.getContent().setOverridesChainId(overridesPair.getValue());
                    technicalLabels.add(OVERRIDES_LABEL_NAME);
                }
                if (chainId.equals(overridesPair.getValue())) {
                    chainExternalEntity.getContent().setOverridden(true);
                    chainExternalEntity.getContent().setOverriddenByChainId(overridesPair.getKey());
                    technicalLabels.add(OVERRIDDEN_LABEL_NAME);
                }
            }
            chainExternalEntity.getContent().setLastImportHash(externalHash);
            return saveChainInTransaction(chainExternalEntity, chainFilesDir, technicalLabels);
        } catch (Exception e) {
            return chainErrorResult(e, chainExternalEntity);
        }
    }

    private static ImportChainResult chainErrorResult(Exception e, ChainExternalEntity chainExternalEntity) {
        ImportChainResult importChainResult = new ImportChainResult();
        importChainResult.setStatus(ImportEntityStatus.ERROR);
        if (e instanceof ChainImportException chainImportException) {
            log.warn("Exception while importing {} ({}) chain: ",
                    chainImportException.getChainName(), chainImportException.getChainId(), e);
            importChainResult.setId(chainImportException.getChainId());
            importChainResult.setName(chainImportException.getChainName());
            importChainResult.setErrorMessage(e.getMessage());
        } else {
            log.warn("Exception while chain import: ", e);
            if (chainExternalEntity != null) {
                importChainResult.setId(chainExternalEntity.getId());
                importChainResult.setName(chainExternalEntity.getName());
            }
            importChainResult.setErrorMessage("Exception while chain import: " + e.getMessage());
        }
        return importChainResult;
    }

    // A null list imports every chain; an empty one imports none
    private boolean shouldCommitChain(List<ChainCommitRequest> commitRequests, String chainId) {
        return isNull(commitRequests) || commitRequests.stream().anyMatch(request -> Objects.equals(request.getId(), chainId));
    }

    private boolean isSameHash(String chainId, String externalHash) {
        String internalHash = chainService.getChainHash(chainId);
        return externalHash.equals(internalHash);
    }

    private ImportChainResult saveChainInTransaction(ChainExternalEntity chainExternalEntity, File chainFilesDir, Set<String> technicalLabels) {
        return transactionTemplate.execute(status -> saveImportedChain(chainExternalEntity, chainFilesDir, technicalLabels));
    }

    static String resolveRootFolderName(ChainExternalEntity chainExternalEntity) {
        MetaInfoExternalEntity metaInfo = chainExternalEntity.getMetaInfo();
        List<String> segments = GroupPathUtils.parseSegments(metaInfo == null ? null : metaInfo.getGroup());
        return segments.isEmpty() ? null : segments.get(0);
    }

    Folder resolveOrCreateRootFolder(ChainExternalEntity chainExternalEntity) {
        String rootFolderName = resolveRootFolderName(chainExternalEntity);
        if (rootFolderName == null) {
            return null;
        }
        Folder existingFolder = folderService.findFirstByName(rootFolderName, null);
        if (existingFolder == null) {
            existingFolder = Folder.builder().name(rootFolderName).build();
            existingFolder = folderService.save(existingFolder, (String) null);
        }
        return existingFolder;
    }

    void removeAllChainElementsBeforeImportUpdate(String chainId) {
        chainFinderService.tryFindById(chainId).ifPresent(chain -> {
            chain.setDefaultSwimlane(null);
            chain.setReuseSwimlane(null);
        });
        elementService.deleteAllByChainIdAndFlush(chainId);
    }

    public ImportChainResult saveImportedChain(ChainExternalEntity chainExternalEntity, File chainFilesDir, Set<String> technicalLabels) {
        Chain currentChainState = chainFinderService.tryFindById(chainExternalEntity.getId()).orElse(null);
        ImportEntityStatus importStatus = currentChainState != null ? ImportEntityStatus.UPDATED : ImportEntityStatus.CREATED;

        if (currentChainState != null) {
            removeAllChainElementsBeforeImportUpdate(currentChainState.getId());
            currentChainState = chainFinderService.tryFindById(chainExternalEntity.getId()).orElse(null);
        }

        Folder existingFolder = resolveOrCreateRootFolder(chainExternalEntity);

        ImportChain importChain = chainModelMapper.map(
                chainExternalEntity,
                chainFilesDir == null ? null : new DirectoryPropertyFileSource(chainFilesDir));

        Chain newChainState = chainExternalEntityMapper.toInternalEntity(ChainExternalMapperEntity.builder()
                .importChain(importChain)
                .existingChain(currentChainState)
                .existingFolder(existingFolder)
                .build());

        replaceTechnicalLabels(technicalLabels, newChainState);

        newChainState.setUnsavedChanges(true);

        persistImportedChainReplacingElements(currentChainState, newChainState);

        logImportAction(newChainState, LogOperation.CREATE_OR_UPDATE);

        chainService.clearContext();

        ImportChainResult result = ImportChainResult.builder()
                .id(newChainState.getId())
                .name(newChainState.getName())
                .deployAction(chainExternalEntity.getContent().getDeployAction())
                .deployments(chainExternalEntity.getContent().getDeployments())
                .status(importStatus)
                .build();

        if (updateMaskedFieldsInConsul && chainExternalEntity.getContent().getMaskedFields() != null) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    updateMaskedFieldsAfterCommit(chainExternalEntity, result);
                }
            });
        }
        return result;
    }

    private void updateMaskedFieldsAfterCommit(ChainExternalEntity chain, ImportChainResult result) {
        try {
            updateMaskedFieldsInConsul(chain);
        } catch (RuntimeException consulFailure) {
            String message = "The chain was saved, but its masked fields could not be updated in Consul.";
            result.setStatus(ImportEntityStatus.ERROR);
            try {
                chainService.invalidateImportHash(chain.getId(), chain.getContent().getLastImportHash());
                result.setErrorMessage(message + " Import the archive again to retry.");
            } catch (RuntimeException hashFailure) {
                consulFailure.addSuppressed(hashFailure);
                result.setErrorMessage(message + " The import hash could not be reset."
                        + " Import the archive again with hash validation disabled.");
            }
            log.warn("Failed to update masked fields in Consul for chain {}", chain.getId(), consulFailure);
        }
    }

    private void updateMaskedFieldsInConsul(ChainExternalEntity chainExternalEntity) {
        chainRuntimeConfigurationService.checkAndSet(
            chainExternalEntity.getId(),
            chainRuntimeConfiguration -> chainRuntimeConfiguration.toBuilder()
                .maskedFields(chainExternalEntity.getContent()
                    .getMaskedFields()
                    .stream()
                    .<MaskedField>map(field -> MaskedFieldImpl.builder()
                        .name(field.getName())
                        .build())
                    .toList())
                .build());
    }

    public static void replaceTechnicalLabels(Set<String> technicalLabels, Chain chain) {
        if (!CollectionUtils.isEmpty(technicalLabels)) {
            // Remove absent labels from db
            chain.getLabels().removeIf(label -> label.isTechnical() && !technicalLabels.contains(label.getName()));
            // Add to database only missing labels
            Set<String> currentChainTechnicalLabels = chain.getLabels().stream().filter(ChainLabel::isTechnical).map(ChainLabel::getName).collect(Collectors.toSet());
            Set<String> technicalLabelsToAdd = technicalLabels.stream().filter(labelName -> !currentChainTechnicalLabels.contains(labelName)).collect(Collectors.toSet());

            technicalLabelsToAdd.forEach(labelName -> chain.addLabel(new ChainLabel(labelName, chain, true)));
        } else {
            chain.getLabels().removeIf(ChainLabel::isTechnical);
        }
    }

    protected String migrateToActualFileVersion(String fileContent) throws Exception {
        try {
            return fileMigrationService.migrate(fileContent, chainImportFileMigrations.stream().map(ImportFileMigration.class::cast).toList());
        } catch (MigrationException exception) {
            String message = nonNull(exception.getEntityId())
                    ? String.format("Failed to migrate data for chain %s (%s): %s",
                    exception.getEntityName(), exception.getEntityId(), exception.getMessage())
                    : String.format("Failed to migrate data for chain: %s", exception.getMessage());
            throw new ChainImportException(exception.getEntityId(), exception.getEntityName(), message);
        }
    }

    private File getChainYAMLFile(File chainDir) {
        File[] chainFiles = chainDir.listFiles((dir, fileName) -> ExportImportUtils.isChainFileName(fileName));

        if (ArrayUtils.isEmpty(chainFiles)) {
            throw new RuntimeException("Directory " + chainDir.getName() + " does not contain chain YAML file");
        }

        return chainFiles[0];
    }

    void makeDeployActions(
            List<ImportChainResult> chainsResult,
            List<ChainCommitRequest> commitRequests,
            Map<String, ChainCommitRequestAction> instructionActions,
            String importId,
            Set<String> technicalLabels
    ) {
        int totalChains = chainsResult.size();
        Map<String, List<Snapshot>> snapshotsByDomain = IntStream.range(0, totalChains)
            // Updating action progress
            .peek(i -> importProgressService.calculateImportStatus(
                    importId, totalChains, i, ImportSessionService.CHAIN_IMPORT_PERCENTAGE_THRESHOLD,
                    ImportSessionService.SNAPSHOT_BUILD_PERCENTAGE_THRESHOLD))
            .mapToObj(chainsResult::get)
            // Filtering out chains that are in error state or should be skipped or ignored
            .filter(chainResult -> !(chainResult.getStatus() == ImportEntityStatus.ERROR
                || chainResult.getStatus() == ImportEntityStatus.SKIPPED
                || chainResult.getStatus() == ImportEntityStatus.IGNORED))
            // Attaching a commit request
            .map(chainResult -> {
                ChainCommitRequest request = getChainCommitRequest(commitRequests, instructionActions, chainResult.getId());
                applyRequestedDeployAction(chainResult, request);
                return Pair.of(request, chainResult);
            })
            // Filtering out chains with NONE deploy action
            .filter(item -> {
                ChainCommitRequestAction action = item.getLeft().getDeployAction();
                return isNull(action) || !ChainCommitRequestAction.NONE.equals(action);
            })
            // Creating snapshots
            .<Pair<Snapshot, Collection<String>>>map(item -> {
                ChainCommitRequest request = item.getLeft();
                ImportChainResult chainResult = item.getRight();
                try {
                    Snapshot snapshot = snapshotService.build(chainResult.getId(), technicalLabels);
                    ChainCommitRequestAction action = request.getDeployAction();
                    Collection<String> domains;
                    if (ChainCommitRequestAction.DEPLOY.equals(action) && CollectionUtils.isNotEmpty(request.getDomains())) {
                        domains = request.getDomains().stream().map(ImportDomainDTO::getName).toList();
                    } else if (isNull(action) || ChainCommitRequestAction.DEPLOY.equals(action)) {
                        // No action, or DEPLOY without domains: deploy to the domains the archive lists
                        domains = Optional.ofNullable(chainResult.getDeployments())
                                .orElse(Collections.emptyList()).stream()
                                .map(DeploymentExternalEntity::getDomain)
                                .toList();
                    } else {
                        domains = Collections.emptyList();
                    }
                    return Pair.of(snapshot, domains);
                } catch (Exception e) {
                    chainResult.setStatus(ImportEntityStatus.ERROR);
                    chainResult.setErrorMessage(SAVED_WITHOUT_SNAPSHOT_ERROR_MESSAGE + e.getMessage());
                }
                return Pair.of(null, Collections.emptyList());
            })
            // Grouping snapshots by target domains
            .flatMap(item -> {
                Snapshot snapshot = item.getLeft();
                Collection<String> domains = item.getRight();
                return domains.stream().map(domain -> Pair.of(domain, snapshot));
            })
            .collect(groupingBy(Pair::getLeft, mapping(Pair::getRight, toList())));

        Map<String, List<ImportChainResult>> resultByChainId = chainsResult.stream()
            .filter(chainResult -> nonNull(chainResult.getId()))
            .collect(groupingBy(ImportChainResult::getId));

        int totalSnapshots = snapshotsByDomain.values().stream().mapToInt(Collection::size).sum();
        AtomicInteger counter = new AtomicInteger(0);

        Consumer<BulkDeploymentResponse> resultConsumer = deployResult -> {
            importProgressService.calculateImportStatus(importId, totalSnapshots, counter.getAndIncrement(),
                ImportSessionService.SNAPSHOT_BUILD_PERCENTAGE_THRESHOLD, 100);

            String chainId = deployResult.getChainId();
            if (BulkDeploymentStatus.FAILED_DEPLOY.equals(deployResult.getStatus())) {
                resultByChainId.getOrDefault(chainId, Collections.emptyList()).forEach(result -> {
                    // One failed domain marks the whole chain ERROR, even when its other domains deployed.
                    result.setStatus(ImportEntityStatus.ERROR);
                    // When a chain fails on several domains, only the last message survives.
                    String message = SAVED_WITHOUT_DEPLOYMENT_ERROR_MESSAGE
                        + String.format("domain %s: %s", deployResult.getDomain().getName(), deployResult.getErrorMessage());
                    result.setErrorMessage(message);
                });
            }
        };

        // Read once for the whole import, before the first domain is deployed
        List<Deployment> replacedDeployments = bulkDeploymentService.findReplacedDeployments(snapshotsByDomain);

        // Deploying snapshots
        snapshotsByDomain.forEach((domain, snapshots) -> {
            Collection<String> domains = Collections.singletonList(domain);
            try {
                bulkDeploymentService.deploySnapshots(snapshots, domains, DeployMode.APPEND, replacedDeployments,
                    resultConsumer);
            } catch (Exception e) {
                DomainType domainType = e instanceof DomainTypeDisabledException ex ? ex.getDomainType() : null;
                bulkDeploymentService.buildResponseForSnapshots(snapshots, domain, domainType,
                    BulkDeploymentStatus.FAILED_DEPLOY, e.getMessage()).forEach(resultConsumer);
            }
        });
    }

    // The result holds the archive's action and domains until the request's action replaces them
    private static void applyRequestedDeployAction(ImportChainResult chainResult, ChainCommitRequest request) {
        ChainCommitRequestAction action = request.getDeployAction();
        if (isNull(action)) {
            return;
        }
        chainResult.setDeployAction(action);
        if (!ChainCommitRequestAction.DEPLOY.equals(action)) {
            chainResult.setDeployments(Collections.emptyList());
        } else if (CollectionUtils.isNotEmpty(request.getDomains())) {
            chainResult.setDeployments(request.getDomains().stream()
                    .<DeploymentExternalEntity>map(domain -> DeploymentExternalEntity.builder().domain(domain.getName()).build())
                    .toList());
        }
    }

    private ChainCommitRequest getChainCommitRequest(
            List<ChainCommitRequest> chainCommitRequests,
            Map<String, ChainCommitRequestAction> instructionActions,
            String id
    ) {
        ChainCommitRequest request = isNull(chainCommitRequests)
                ? ChainCommitRequest.builder().build()
                : chainCommitRequests.stream()
                        .filter(each -> StringUtils.equals(id, each.getId()))
                        .findAny()
                        .orElse(ChainCommitRequest.builder()
                            .deployAction(ChainCommitRequestAction.NONE)
                            .build());
        ChainCommitRequestAction instructionAction = instructionActions.get(id);
        return isNull(instructionAction)
                ? request
                : ChainCommitRequest.builder().id(id).deployAction(instructionAction).domains(request.getDomains()).build();
    }

    private void persistImportedChainReplacingElements(Chain currentChainState, Chain newChainState) {
        SwimlaneChainElement defaultSwimlane = null;
        SwimlaneChainElement reuseSwimlane = null;
        if (currentChainState != null) {
            defaultSwimlane = newChainState.getDefaultSwimlane();
            reuseSwimlane = newChainState.getReuseSwimlane();
            newChainState.setDefaultSwimlane(null);
            newChainState.setReuseSwimlane(null);
        }

        elementService.replaceImportedChainElements(newChainState.getElements());

        dependencyService.setActualizedElementDependencyStates(
                Collections.emptySet(),
                newChainState.getDependencies());

        if (currentChainState != null) {
            newChainState.setDefaultSwimlane(defaultSwimlane);
            newChainState.setReuseSwimlane(reuseSwimlane);
        }

        finalizeImportedChainPersistence(currentChainState, newChainState);
    }

    private void persistImportedChainMergingElements(Chain currentChainState, Chain newChainState) {
        dependencyService.setActualizedElementDependencyStates(
                currentChainState != null ? currentChainState.getDependencies() : Collections.emptySet(),
                newChainState.getDependencies());

        elementService.setActualizedChainElements(
                currentChainState != null ? currentChainState.getElements() : Collections.emptyList(),
                newChainState.getElements());

        finalizeImportedChainPersistence(currentChainState, newChainState);
    }

    private void finalizeImportedChainPersistence(Chain currentChainState, Chain newChainState) {
        if (newChainState.getParentFolder() != null) {
            newChainState.setParentFolder(folderService.setActualizedFolderState(newChainState.getParentFolder()));
        }

        chainService.setActualizedChainState(currentChainState, newChainState);
    }

    private void logImportAction(@NonNull Chain chain, LogOperation operation) {
        actionsLogService.logAction(ActionLog.builder()
                .entityType(EntityType.CHAINS)
                .entityName(chain.getName())
                .operation(operation)
                .entityId(chain.getId())
                .parentType(chain.getParentFolder() == null ? null : EntityType.FOLDER)
                .parentId(chain.getParentFolder() == null ? null : chain.getParentFolder().getId())
                .parentName(chain.getParentFolder() == null ? null : chain.getParentFolder().getName())
                .build());
    }

    /**
     * Used by {@link ImportService#importFile} for backward capability with import V1 API
     */
    @Deprecated(since = "2023.4")
    public List<ImportChainResult> restoreChainsFromDirBackward(File importDirectory, List<ChainCommitRequest> commitRequests, String importId, Set<String> technicalLabels) {
        RestoredChains restored = restoreChainsFromDir(importDirectory, commitRequests, importId, technicalLabels, false);
        // ImportService takes the action from the chain's commit request, or from its result where it has no request
        Map<String, ChainCommitRequestAction> instructionActions = restored.instructions().chainsToImport();
        restored.chainResults().stream()
                .filter(result -> nonNull(instructionActions.get(result.getId())))
                .forEach(result -> result.setDeployAction(instructionActions.get(result.getId())));
        if (nonNull(commitRequests)) {
            commitRequests.stream()
                    .filter(request -> nonNull(instructionActions.get(request.getId())))
                    .forEach(request -> request.setDeployAction(instructionActions.get(request.getId())));
        }
        return restored.chainResults();
    }

    /**
     * Used by {@link ImportService#restoreChainFromYaml} for backward capability with import V1 V2 API
     */
    @Deprecated(since = "2023.4")
    public void saveImportedChainBackward(Chain importedChain) {
        Chain currentChainState = chainFinderService.tryFindById(importedChain.getId()).orElse(null);
        if (currentChainState != null) {
            ChainUtils.chainPropertiesInitialization(currentChainState);
        }
        persistImportedChainMergingElements(currentChainState, importedChain);
    }
}
