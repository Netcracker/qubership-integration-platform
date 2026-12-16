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

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ArrayUtils;
import org.qubership.integration.platform.runtime.catalog.context.RequestIdContext;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.ImportResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportChainsAndInstructionsResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportContextServiceAndInstructionsResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportSystemsAndInstructionsResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.GeneralImportInstructionsConfig;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ImportInstructionResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.variable.ImportVariablesResult;
import org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.exportimport.instructions.GeneralInstructionsMapper;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.ImportSession;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.instructions.ImportInstruction;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportPreviewResponse;
import org.qubership.integration.platform.runtime.catalog.rest.v3.dto.exportimport.ImportRequest;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.difference.ChainDifferenceRequest;
import org.qubership.integration.platform.runtime.catalog.service.difference.EntityDifferenceResult;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.service.variables.CommonVariablesService;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.ARCH_PARENT_DIR;
import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.CHAINS_ARCH_PARENT_DIR;

@Slf4j
@Service
public class GeneralImportService {

    private static final String VARIABLES_ARCH_PARENT_DIR = "variables";
    private static final String NOTHING_TO_IMPORT_MESSAGE =
            "Nothing to import: the archive contains no chains, services, variables, or import instructions."
                    + " Expected chains/<id>/, services/<id>/, variables/common-variables.yaml, or ";

    private final CommonVariablesService commonVariablesService;
    private final SystemExportImportService systemExportImportService;
    private final ContextExportImportService contextExportImportService;
    private final MCPSystemImportExportService mcpSystemImportExportService;
    private final ChainImportService chainImportService;
    private final ImportSessionService importSessionService;
    private final ActionsLogService actionsLogService;
    private final ImportInstructionsService importInstructionsService;
    private final GeneralInstructionsMapper generalInstructionsMapper;

    @Autowired
    public GeneralImportService(
            CommonVariablesService commonVariablesService,
            SystemExportImportService systemExportImportService,
            ContextExportImportService contextExportImportService,
            MCPSystemImportExportService mcpSystemImportExportService,
            ChainImportService chainImportService,
            ImportSessionService importSessionService,
            ActionsLogService actionsLogService,
            ImportInstructionsService importInstructionsService,
            GeneralInstructionsMapper generalInstructionsMapper
    ) {
        this.commonVariablesService = commonVariablesService;
        this.systemExportImportService = systemExportImportService;
        this.contextExportImportService = contextExportImportService;
        this.mcpSystemImportExportService = mcpSystemImportExportService;
        this.chainImportService = chainImportService;
        this.importSessionService = importSessionService;
        this.actionsLogService = actionsLogService;
        this.importInstructionsService = importInstructionsService;
        this.generalInstructionsMapper = generalInstructionsMapper;
    }

    public List<ImportSession> getImportSessions() {
        return importSessionService.getImportSessions();
    }

    @Nullable
    public ImportSession getImportSession(String importId) {
        return importSessionService.getImportSession(importId);
    }

    public ImportPreviewResponse getImportPreview(MultipartFile file) {
        File unpackedDirectory = null;

        try {
            unpackedDirectory = unpackDirectory(file);

            List<ImportInstruction> importInstructions;
            File importInstructionsConfigFile = new File(unpackedDirectory, importInstructionsService.getInstructionsFileName());
            if (importInstructionsConfigFile.exists()) {
                importInstructions = importInstructionsService.getImportInstructionsForPreview(importInstructionsConfigFile);
            } else {
                importInstructions = importInstructionsService.getAllImportInstructions();
            }

            GeneralImportInstructionsConfig instructionsConfig = generalInstructionsMapper.asConfig(importInstructions);
            return ImportPreviewResponse.builder()
                    .variables(commonVariablesService.importVariablePreviewResult(file))
                    .chains(chainImportService.getChainsImportPreview(unpackedDirectory, instructionsConfig.getChains()))
                    .systems(systemExportImportService.getSystemsImportPreview(unpackedDirectory, instructionsConfig.getServices()))
                    .contextService(contextExportImportService.getContextServiceImportPreview(unpackedDirectory, instructionsConfig.getContextServices()))
                    .mcpService(mcpSystemImportExportService.getImportPreview(unpackedDirectory, instructionsConfig.getMcpServices()))
                    .instructions(generalInstructionsMapper.asDTO(importInstructions))
                    .build();
        } finally {
            ExportImportUtils.deleteFile(unpackedDirectory);
        }
    }

    public EntityDifferenceResult compareImportEntities(MultipartFile file, ChainDifferenceRequest diffRequest) {
        File unpackedDirectory = null;

        try {
            unpackedDirectory = unpackDirectory(file);
            return chainImportService.compareChains(unpackedDirectory, diffRequest);
        } finally {
            ExportImportUtils.deleteFile(unpackedDirectory);
        }
    }

    public Chain extractChain(MultipartFile file, String chainId) {
        File unpackedDirectory = null;
        try {
            unpackedDirectory = unpackDirectory(file);
            return chainImportService.extractChain(unpackedDirectory, chainId);
        } finally {
            ExportImportUtils.deleteFile(unpackedDirectory);
        }
    }

    public String importFileAsync(MultipartFile file, ImportRequest importRequest, Set<String> technicalLabels, boolean validateByHash) {
        File unpackedDirectory = unpackDirectory(file);
        String importId = UUID.randomUUID().toString();
        logImportAction(file.getOriginalFilename(), importId);
        return importDirectoryAsync(unpackedDirectory, importRequest, technicalLabels, validateByHash, importId);
    }

    public String importDirectoryAsync(
            File importDirectory,
            ImportRequest importRequest,
            Set<String> technicalLabels,
            boolean validateByHash
    ) {
        return importDirectoryAsync(importDirectory, importRequest, technicalLabels, validateByHash, null);
    }

    public String importDirectoryAsync(
            File importDirectory,
            ImportRequest importRequest,
            Set<String> technicalLabels,
            boolean validateByHash,
            String nullableImportId
    ) {
        String importId = nullableImportId != null ? nullableImportId : UUID.randomUUID().toString();

        importSessionService.deleteObsoleteImportSessionStatuses();
        importSessionService.setImportProgressPercentage(importId, 0);


        String requestId = RequestIdContext.get();
        CompletableFuture.supplyAsync(() -> {
            RequestIdContext.set(requestId);

            log.info("Import session {} started", importId);

            if (containsNothingImportable(importDirectory)) {
                throw new RuntimeException(
                        NOTHING_TO_IMPORT_MESSAGE + importInstructionsService.getInstructionsFileName());
            }

            ArrayList<ImportInstructionResult> importInstructionResults = new ArrayList<>();

            File importInstructionsConfigFile = new File(importDirectory, importInstructionsService.getInstructionsFileName());
            systemExportImportService.verifyArchiveApiOwnership(
                    importDirectory, importRequest.getSystemsCommitRequest(), importInstructionsConfigFile);
            if (importInstructionsConfigFile.exists()) {
                log.info("Start uploading import instructions");

                importInstructionResults.addAll(
                        importInstructionsService.uploadImportInstructionsConfig(importInstructionsConfigFile, technicalLabels)
                );
            }

            ImportVariablesResult variablesResult = commonVariablesService
                    .importVariables(importDirectory, importRequest.getVariablesCommitRequest());
            ImportSystemsAndInstructionsResult importSystemsAndInstructionsResult = systemExportImportService
                    .importSystems(importDirectory, importRequest.getSystemsCommitRequest(), importId, technicalLabels);
            ImportContextServiceAndInstructionsResult importChainsAndContextInstructionsResult = contextExportImportService
                    .importContextService(importDirectory, importRequest.getSystemsCommitRequest(), importId);
            ImportSystemsAndInstructionsResult importMcpSystemsAndInstructionsResult = mcpSystemImportExportService
                    .importSystems(importDirectory, importRequest.getSystemsCommitRequest(), importId);
            ImportChainsAndInstructionsResult importChainsAndInstructionsResult = chainImportService
                    .importChains(importDirectory, importRequest.getChainCommitRequests(), importId, technicalLabels, validateByHash);

            importInstructionResults.addAll(importChainsAndInstructionsResult.instructionResults());
            importInstructionResults.addAll(importSystemsAndInstructionsResult.instructionResults());
            importInstructionResults.addAll(importChainsAndContextInstructionsResult.instructionResults());
            importInstructionResults.addAll(importMcpSystemsAndInstructionsResult.instructionResults());
            importInstructionResults.addAll(variablesResult.getInstructions());
            return ImportResult.builder()
                    .chains(importChainsAndInstructionsResult.chainResults())
                    .systems(importSystemsAndInstructionsResult.importSystemResults())
                    .contextService(importChainsAndContextInstructionsResult.importSystemResults())
                    .mcpService(importMcpSystemsAndInstructionsResult.importSystemResults())
                    .variables(variablesResult.getVariables())
                    .instructionsResult(importInstructionResults)
                    .build();
        }).whenCompleteAsync((response, throwable) -> {
            RequestIdContext.set(requestId);

            completeAsyncImport(importId, response, importDirectory, throwable);
        });
        return importId;
    }

    private void completeAsyncImport(String importId, ImportResult importResult, File unpackedDirectory, Throwable throwable) {
        ExportImportUtils.deleteFile(unpackedDirectory);
        ImportSession importSession = new ImportSession();
        importSession.setId(importId);
        importSession.setCompletion(100);
        if (importResult != null) {
            importSession.setResult(importResult);
        }
        if (throwable != null) {
            String errorMessage = throwable instanceof CompletionException exception
                    ? exception.getCause().getMessage()
                    : throwable.getMessage();
            importSession.setError(errorMessage);
            log.error("Error async importing file", throwable);
        }

        importSessionService.saveImportSession(importSession);
    }

    // Each clause mirrors the reader it stands for: chains are read per directory, while plain,
    // context and MCP services all live under the services directory.
    private boolean containsNothingImportable(File importDirectory) {
        return ArrayUtils.isEmpty(new File(importDirectory, CHAINS_ARCH_PARENT_DIR).listFiles(File::isDirectory))
                && ArrayUtils.isEmpty(new File(importDirectory, ARCH_PARENT_DIR).listFiles())
                && ArrayUtils.isEmpty(new File(importDirectory, VARIABLES_ARCH_PARENT_DIR).listFiles())
                && !new File(importDirectory, importInstructionsService.getInstructionsFileName()).exists();
    }

    private File unpackDirectory(MultipartFile file) {
        File unpackDirectory = null;
        try (InputStream is = file.getInputStream()) {
            unpackDirectory = unpackZIP(is);
        } catch (Exception e) {
            ExportImportUtils.deleteFile(unpackDirectory);
            log.warn("Exception while extract files from zip", e);
            throw new RuntimeException("Exception while extract files from zip", e);
        }

        return unpackDirectory;
    }

    private File unpackZIP(InputStream is) throws IOException {
        return ExportImportUtils.extractDirectoriesFromZip(is, UUID.randomUUID().toString());
    }

    private void logImportAction(String archiveName, String importId) {
        actionsLogService.logAction(ActionLog.builder()
                .entityType(EntityType.CHAINS)
                .entityId(importId)
                .entityName(archiveName)
                .operation(LogOperation.IMPORT)
                .build());
    }
}
