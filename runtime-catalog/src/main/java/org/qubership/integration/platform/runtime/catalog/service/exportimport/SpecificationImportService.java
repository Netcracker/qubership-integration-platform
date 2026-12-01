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
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.SwaggerSpecificationParser;
import org.qubership.integration.platform.parsers.resolvers.wsdl.WsdlRootFileParser;
import org.qubership.integration.platform.runtime.catalog.context.RequestIdContext;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.CatalogRuntimeException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportWarningException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarVersionException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.ConfigParameter;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SpecificationGroupRepository;
import org.qubership.integration.platform.runtime.catalog.service.ConfigParameterService;
import org.qubership.integration.platform.runtime.catalog.service.SpecificationGroupService;
import org.qubership.integration.platform.runtime.catalog.service.SystemBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.parsers.OperationParserService;
import org.qubership.integration.platform.runtime.catalog.util.MultipartFileUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.util.Objects.nonNull;
import static org.qubership.integration.platform.runtime.catalog.service.AbstractSpecificationGroupService.SYSTEM_NOT_FOUND_ERROR_MESSAGE;

@Slf4j
@Service
@Scope(value = ConfigurableBeanFactory.SCOPE_SINGLETON)
public class SpecificationImportService {
    private static final String IMPORT_SESSION_NOT_FOUND_MESSAGE = "Import session with specified id not found";
    private static final String SET_IMPORT_SESSION_STATUS_MESSAGE = "Unable to set import session status";
    private static final Pattern WSDL_EXTENSION_PATTERN = Pattern.compile("^.*\\.(WSDL)$", Pattern.CASE_INSENSITIVE);

    private final OperationParserService operationParserService;
    private final SpecificationGroupRepository specificationGroupRepository;
    private final ProtocolExtractionService protocolExtractionService;
    private final ConfigParameterService configParameterService;
    private final ObjectMapper objectMapper;
    private final SystemBaseService systemBaseService;
    private final SystemModelBaseService systemModelService;
    private final SpecificationGroupService specificationGroupService;
    private final TransactionHandler transactionHandler;
    private final WsdlRootFileParser wsdlRootFileParser;

    @Autowired
    public SpecificationImportService(OperationParserService operationParserService,
                                      SpecificationGroupRepository specificationGroupRepository,
                                      ConfigParameterService configParameterService,
                                      ProtocolExtractionService protocolExtractionService,
                                      @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
                                      SystemBaseService systemBaseService,
                                      SystemModelBaseService systemModelService,
                                      SpecificationGroupService specificationGroupService,
                                      TransactionHandler transactionHandler,
                                      WsdlRootFileParser wsdlRootFileParser
    ) {
        this.operationParserService = operationParserService;
        this.specificationGroupRepository = specificationGroupRepository;
        this.protocolExtractionService = protocolExtractionService;
        this.configParameterService = configParameterService;
        this.objectMapper = objectMapper;
        this.systemBaseService = systemBaseService;
        this.systemModelService = systemModelService;
        this.specificationGroupService = specificationGroupService;
        this.transactionHandler = transactionHandler;
        this.wsdlRootFileParser = wsdlRootFileParser;
    }

    @AllArgsConstructor
    @NoArgsConstructor
    @Getter
    private static class ImportSessionStatusDTO {
        private boolean importIsDone;
        private String errorMessage;
        private String warningMessage;
        private String stackTrace;
        private boolean business;
    }

    public static final String SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE = "specification-import-status";

    public Boolean importSessionIsDone(String importId) {
        ImportSessionStatusDTO sessionStatus = getImportSessionStatus(importId);

        if (sessionStatus.isBusiness()) {
            throw new SpecificationImportException(sessionStatus.getErrorMessage());
        }
        // Keep a failed status so a repeat poll still reports the cause.
        // deleteObsoleteImportSessionStatuses() drops it later.
        if (!StringUtils.isBlank(sessionStatus.getErrorMessage())) {
            throw new SpecificationImportException(sessionStatus.getErrorMessage(), sessionStatus.getStackTrace());
        }
        if (!StringUtils.isBlank(sessionStatus.getWarningMessage())) {
            throw new SpecificationImportWarningException(sessionStatus.getWarningMessage(), sessionStatus.getStackTrace());
        }
        if (sessionStatus.isImportIsDone()) {
            deleteImportSessionStatus(importId);
        }

        return sessionStatus.isImportIsDone();
    }

    private void deleteImportSessionStatus(String importId) {
        configParameterService.deleteByName(SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, importId);
    }

    public record GroupImport(String groupId, String importId) { }

    private record SpecificationUpload(OperationProtocol protocol, List<SpecificationSource> sources) { }

    public GroupImport importSpecificationGroup(String systemId, String name, String protocol, MultipartFile[] files) {
        IntegrationSystem system = systemBaseService.getByIdOrNull(systemId);
        if (system == null) {
            throw new SpecificationImportException(SYSTEM_NOT_FOUND_ERROR_MESSAGE);
        }

        SpecificationUpload upload = prepareUpload(system, protocol, files);
        SpecificationGroup group = specificationGroupService.createAndSaveSpecificationGroupWithProtocol(system, name, upload.protocol());
        return new GroupImport(group.getId(), startImport(group.getId(), upload, true));
    }

    public String importSpecification(String specificationGroupId, MultipartFile[] files) {
        return importSpecification(specificationGroupId, files, false);
    }

    public String importSpecification(String specificationGroupId, MultipartFile[] files, boolean removeGroupOnFailure) {
        IntegrationSystem system = specificationGroupRepository.getReferenceById(specificationGroupId).getSystem();
        SpecificationUpload upload = prepareUpload(system, null, files);
        return startImport(specificationGroupId, upload, removeGroupOnFailure);
    }

    private SpecificationUpload prepareUpload(IntegrationSystem system, String requestedProtocol, MultipartFile[] files) {
        Collection<MultipartFile> extractedFiles;
        try {
            extractedFiles = MultipartFileUtils.extractArchives(files);
        } catch (IOException exception) {
            throw new SpecificationImportException(ExportImportConstants.INVALID_INPUT_FILE_ERROR_MESSAGE, exception);
        }

        OperationProtocol protocol = protocolExtractionService.getOperationProtocol(extractedFiles);
        OperationProtocol expectedProtocol = system.getProtocol();
        if (expectedProtocol == null && StringUtils.isNotBlank(requestedProtocol)) {
            expectedProtocol = OperationProtocol.fromValue(requestedProtocol);
            if (expectedProtocol == null) {
                throw new SpecificationImportException("Unsupported protocol: " + requestedProtocol);
            }
        }
        if (expectedProtocol != null && expectedProtocol != protocol) {
            throw new SpecificationImportException(ExportImportConstants.DIFFERENT_PROTOCOL_ERROR_MESSAGE);
        }
        if (protocol == null) {
            throw new SpecificationImportException("Unsupported specification protocol");
        }
        systemBaseService.validateSpecificationProtocol(system, protocol);
        return new SpecificationUpload(protocol, getSpecificationSources(protocol, extractedFiles));
    }

    private String startImport(String specificationGroupId, SpecificationUpload upload, boolean removeGroupOnFailure) {
        deleteObsoleteImportSessionStatuses();
        String importId = UUID.randomUUID().toString();
        startImportSessionStatus(importId);
        String requestId = RequestIdContext.get();

        StringBuilder message = new StringBuilder();
        CompletableFuture<SystemModel> future = operationParserService.parse(
                upload.protocol().getType(),
                specificationGroupId,
                upload.sources(),
                upload.protocol(),
                Collections.emptySet(),
                message::append
        ).thenApply(model -> compileModelLibraryOrDeleteModel(requestId, model));

        future.whenComplete((model, error) -> {
            onImportSpecificationTaskComplete(importId, error, message.toString());
            if (error != null && removeGroupOnFailure && !(error.getCause() instanceof SpecificationSimilarVersionException)) {
                removeSpecificationGroup(specificationGroupId);
            }
        });

        return importId;
    }

    public CompletableFuture<SystemModel> importSimpleSpecification(String fileName,
                                                                    String specificationGroupId,
                                                                    String specificationType,
                                                                    String content,
                                                                    Set<String> oldSystemModelsIds,
                                                                    Consumer<String> messageHandler) {
        SpecificationSource source = SpecificationSource.builder()
                .name(fileName)
                .isMainSource(true)
                .source(content)
                .build();
        Collection<SpecificationSource> sources = Collections.singletonList(source);

        String requestId = RequestIdContext.get();
        return operationParserService.parse(
                        specificationType.toLowerCase(),
                        specificationGroupId,
                        sources,
                        null,
                        oldSystemModelsIds,
                        messageHandler)
                .thenApply(model -> compileModelLibraryOrDeleteModel(requestId, model));
    }

    private SystemModel compileModelLibraryOrDeleteModel(String requestId, SystemModel model) {
        try {
            RequestIdContext.set(requestId);
            systemModelService.patchModelWithCompiledLibrary(model);
            return systemModelService.save(model);
        } catch (Exception exception) {
            // The caller reports this exception, so anything the rollback throws must not replace it.
            try {
                systemModelService.delete(model);
            } catch (Exception deleteException) {
                log.error("Failed to remove specification {} after a failed import", model.getId(), deleteException);
                exception.addSuppressed(deleteException);
            }
            throw exception;
        }
    }

    // The rollback runs on the future's completion thread, which has no session of its own.
    private void removeSpecificationGroup(String specificationGroupId) {
        try {
            transactionHandler.runInNewTransaction(() -> specificationGroupService.delete(specificationGroupId));
        } catch (Exception exception) {
            log.warn("Failed to remove specification group {} after a failed import",
                    specificationGroupId, exception);
        }
    }

    private boolean isMainSpecificationSource(OperationProtocol protocol, MultipartFile file) throws IOException {
        if (protocol == OperationProtocol.SOAP) {
            return WSDL_EXTENSION_PATTERN.matcher(String.valueOf(file.getOriginalFilename())).matches()
                    && isMainSource(file.getBytes());
        }
        if (protocol == OperationProtocol.HTTP || OperationProtocol.isAsyncProtocol(protocol)) {
            try {
                return protocolExtractionService.detectFileProtocol(file) == protocol;
            } catch (IOException e) {
                return false;
            }
        }
        return protocol == OperationProtocol.GRAPHQL;
    }

    /**
     * Checks whether the given WSDL content represents a main source by verifying the presence
     * of both {@literal <binding>} and {@literal <service>} elements.
     *
     * @param content the byte array of the WSDL file content
     * @return true if both binding and service tags are found; false otherwise
     */
    private boolean isMainSource(byte[] content) {
        String wsdlString = new String(content, StandardCharsets.UTF_8);
        return wsdlRootFileParser.checkRootFile(wsdlString);
    }


    private List<SpecificationSource> getSpecificationSources(
            OperationProtocol protocol,
            Collection<MultipartFile> files
    ) {
        List<SpecificationSource> specificationSources = files.stream().map(file -> {
            try {
                String content = new String(file.getBytes(), StandardCharsets.UTF_8);
                return SpecificationSource.builder()
                        .name(file.getOriginalFilename())
                        .isMainSource(isMainSpecificationSource(protocol, file))
                        .source(content)
                        .build();
            } catch (IOException exception) {
                throw new SpecificationImportException(ExportImportConstants.INVALID_INPUT_FILE_ERROR_MESSAGE, exception);
            }
        }).collect(Collectors.toList());
        long mainSourceCount = specificationSources.stream().filter(SpecificationSource::isMainSource).count();
        if (mainSourceCount > 1 && protocol == OperationProtocol.HTTP) {
            selectOpenApiRoot(specificationSources);
        } else if (mainSourceCount > 1 && OperationProtocol.isAsyncProtocol(protocol)) {
            throw new SpecificationImportException(ExportImportConstants.MULTIPLE_MAIN_SOURCES_ERROR_MESSAGE);
        }
        if (mainSourceCount == 0 && protocol != OperationProtocol.GRPC) {
            specificationSources.getFirst().setMainSource(true);
        }
        return specificationSources;
    }

    private static void selectOpenApiRoot(List<SpecificationSource> sources) {
        var parserSources = sources.stream()
                .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                        source.getName(), source.getSource(), source.isMainSource()))
                .toList();
        try {
            String root = SwaggerSpecificationParser.selectUploadRoot(parserSources);
            sources.forEach(source -> source.setMainSource(root.equals(source.getName())));
        } catch (SpecificationParserException | IllegalArgumentException e) {
            throw new SpecificationImportException(e.getMessage(), e);
        }
    }

    private void onImportSpecificationTaskComplete(String importId, Throwable exception, String additionalMessage) {
        String errorMessage = null;
        String stackTrace = null;
        boolean business = false;
        if (nonNull(exception)) {
            Throwable cause = nonNull(exception.getCause()) ? exception.getCause() : exception;
            errorMessage = cause.getMessage();
            if (cause instanceof CatalogRuntimeException catalogRuntimeException
                    && catalogRuntimeException.getOriginalException() != null) {
                errorMessage += ". " + catalogRuntimeException.getOriginalException().getMessage();
            }
            if (StringUtils.isNotBlank(additionalMessage)) {
                errorMessage += " " + additionalMessage;
            }
            business = cause instanceof SpecificationSimilarVersionException;
            if (cause instanceof CatalogRuntimeException catalogRuntimeException) {
                stackTrace = Optional.ofNullable(catalogRuntimeException.getOriginalException())
                        .map(ExceptionUtils::getStackTrace)
                        .orElse(null);
            }
            if (business) {
                log.warn("Specification import {} rejected: {}", importId, errorMessage);
            } else {
                log.error("Specification import {} failed: {}", importId, errorMessage, exception);
            }
        }
        saveImportSessionStatus(importId, true, errorMessage, additionalMessage, stackTrace, business);
    }

    private void saveImportSessionStatus(
            String importId,
            boolean importIsDone,
            String errorMessage,
            String warningMessage,
            String stackTrace,
            boolean business
    ) {
        ImportSessionStatusDTO dto = new ImportSessionStatusDTO(importIsDone, errorMessage, warningMessage, stackTrace, business);
        ConfigParameter cp = new ConfigParameter(SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, importId);
        try {
            cp.setString(objectMapper.writeValueAsString(dto));
            configParameterService.update(cp);
        } catch (JsonProcessingException e) {
            throw new SpecificationImportException(SET_IMPORT_SESSION_STATUS_MESSAGE, e);
        }
    }

    private void deleteObsoleteImportSessionStatuses() {
        final int entityExpiredTimeoutMinutes = 15;

        List<ConfigParameter> params = configParameterService.findAllByNamespace(SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE);
        for (ConfigParameter cp : params) {
            if (cp.getModifiedWhen().before(
                    Timestamp.valueOf(LocalDateTime.now().minusMinutes(entityExpiredTimeoutMinutes)))) {
                configParameterService.delete(cp);
            }
        }
    }

    private void startImportSessionStatus(String importId) {
        saveImportSessionStatus(importId, false, null, null, null, false);
    }

    @SuppressWarnings("checkstyle:EmptyCatchBlock")
    private ImportSessionStatusDTO getImportSessionStatus(String importId) {
        ConfigParameter cp = configParameterService.findByName(SPECIFICATION_IMPORT_STATUS_CONFIG_NAMESPACE, importId);
        String rawStatusData = cp == null ? null : cp.getString();

        ImportSessionStatusDTO status = null;
        try {
            status = objectMapper.readValue(rawStatusData, ImportSessionStatusDTO.class);
        } catch (JsonProcessingException | RuntimeException ignored) { }
        if (status == null) {
            throw new SpecificationImportException(IMPORT_SESSION_NOT_FOUND_MESSAGE);
        }
        return status;
    }
}

