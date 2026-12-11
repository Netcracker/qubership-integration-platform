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
import graphql.parser.ParserOptions;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.input.XmlStreamReaderException;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.qubership.integration.platform.codegen.graphql.configuration.GraphQLCodegenConfiguration;
import org.qubership.integration.platform.io.model.exportimport.ExportImportConstants;
import org.qubership.integration.platform.parsers.SpecificationParserException;
import org.qubership.integration.platform.parsers.impl.GraphqlSpecificationParser;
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
import org.qubership.integration.platform.util.XmlSourceEncoding;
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
import java.util.concurrent.CompletionException;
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
    private static final Pattern GRAPHQL_EXTENSION_PATTERN = Pattern.compile(".*\\.(?:graphql|graphqls|gql)$", Pattern.CASE_INSENSITIVE);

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
    @Qualifier("graphqlOperationParserOptions")
    private ParserOptions graphqlParserOptions = GraphQLCodegenConfiguration.graphqlOperationParserOptions();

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
        SpecificationGroup group = specificationGroupService.createImportGroup(system, name);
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
        if (protocol == null) {
            List<String> schemas = extractedFiles.stream().map(MultipartFile::getOriginalFilename)
                    .filter(Objects::nonNull).filter(name -> StringUtils.endsWithIgnoreCase(name, ".xsd")).toList();
            if (!schemas.isEmpty()) {
                throw new SpecificationImportException("No WSDL definition was found alongside " + String.join(", ", schemas)
                        + ". Upload a WSDL file with its XSD dependencies.");
            }
            throw new SpecificationImportException("Unsupported specification protocol");
        }
        if (expectedProtocol != null && expectedProtocol != protocol) {
            throw new SpecificationImportException(ExportImportConstants.DIFFERENT_PROTOCOL_ERROR_MESSAGE);
        }
        systemBaseService.validateSpecificationProtocol(system, protocol);
        return new SpecificationUpload(protocol, getSpecificationSources(protocol, extractedFiles));
    }

    private String startImport(String specificationGroupId, SpecificationUpload upload, boolean removeGroupOnFailure) {
        deleteObsoleteImportSessionStatuses();
        String importId = UUID.randomUUID().toString();
        startImportSessionStatus(importId);
        StringBuilder message = new StringBuilder();
        CompletableFuture<SystemModel> future = operationParserService.parse(
                upload.protocol().getType(),
                specificationGroupId,
                upload.sources(),
                upload.protocol(),
                Collections.emptySet(),
                message::append
        );

        future.whenComplete((model, error) -> {
            Throwable cause = error instanceof CompletionException ? error.getCause() : error;
            if (cause != null && removeGroupOnFailure && !(cause instanceof SpecificationSimilarVersionException)) {
                removeSpecificationGroup(specificationGroupId);
            }
            onImportSpecificationTaskComplete(importId, cause, message.toString());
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
            transactionHandler.runInNewTransaction(() -> specificationGroupService.deleteEmptyImportGroup(specificationGroupId));
        } catch (Exception exception) {
            log.warn("Failed to remove specification group {} after a failed import",
                    specificationGroupId, exception);
        }
    }

    private boolean isMainSpecificationSource(OperationProtocol protocol, MultipartFile file, String source) {
        if (protocol == OperationProtocol.SOAP) {
            return WSDL_EXTENSION_PATTERN.matcher(String.valueOf(file.getOriginalFilename())).matches()
                    && wsdlRootFileParser.checkRootFile(XmlSourceEncoding.parserText(source));
        }
        if (protocol == OperationProtocol.HTTP || OperationProtocol.isAsyncProtocol(protocol)) {
            try {
                return protocolExtractionService.detectFileProtocol(file) == protocol;
            } catch (IOException e) {
                return false;
            }
        }
        return protocol == OperationProtocol.GRAPHQL
                && GRAPHQL_EXTENSION_PATTERN.matcher(String.valueOf(file.getOriginalFilename())).matches();
    }

    private List<SpecificationSource> getSpecificationSources(
            OperationProtocol protocol,
            Collection<MultipartFile> files
    ) {
        List<SpecificationSource> specificationSources = files.stream().map(file -> {
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (IOException exception) {
                throw new SpecificationImportException(ExportImportConstants.INVALID_INPUT_FILE_ERROR_MESSAGE, exception);
            }
            String content;
            if (protocol == OperationProtocol.SOAP && XmlSourceEncoding.isXmlFile(file.getOriginalFilename())) {
                try {
                    content = XmlSourceEncoding.fromBytes(bytes);
                } catch (IOException exception) {
                    throw new SpecificationImportException(
                            xmlEncodingErrorMessage(file.getOriginalFilename(), bytes, exception), exception);
                }
            } else {
                content = new String(bytes, StandardCharsets.UTF_8);
            }
            return SpecificationSource.builder()
                    .name(file.getOriginalFilename())
                    .isMainSource(isMainSpecificationSource(protocol, file, content))
                    .source(content)
                    .build();
        }).collect(Collectors.toList());
        List<SpecificationSource> mainSources = specificationSources.stream()
                .filter(SpecificationSource::isMainSource)
                .toList();
        if (mainSources.size() > 1 && protocol == OperationProtocol.HTTP) {
            selectOpenApiRoot(specificationSources);
        } else if (mainSources.size() > 1 && protocol == OperationProtocol.GRAPHQL) {
            selectGraphqlRoot(specificationSources);
        } else if (mainSources.size() > 1 && OperationProtocol.isAsyncProtocol(protocol)) {
            String filesList = mainSources.stream()
                    .map(SpecificationSource::getName)
                    .collect(Collectors.joining(", "));
            throw new SpecificationImportException(
                    "The upload contains more than one AsyncAPI definition (" + filesList
                            + "). Upload one definition and its dependencies at a time.");
        }
        if (mainSources.isEmpty() && protocol != OperationProtocol.GRPC) {
            specificationSources.getFirst().setMainSource(true);
        }
        return specificationSources;
    }

    private static String xmlEncodingErrorMessage(String fileName, byte[] bytes, IOException failure) {
        String name = fileName == null || fileName.isBlank() ? "XML source" : fileName;
        String recovery = " Save the file in its declared encoding and upload the file again.";
        String encoding = extractDeclaredXmlEncoding(bytes);
        if (failure instanceof XmlStreamReaderException xmlFailure) {
            String bomEncoding = xmlFailure.getBomEncoding();
            String declared = xmlFailure.getXmlEncoding();
            if (bomEncoding != null && declared != null && !bomEncoding.equalsIgnoreCase(declared)
                    && !"UTF-16".equalsIgnoreCase(declared) && !"UTF-32".equalsIgnoreCase(declared)) {
                return "Cannot read '" + name + "'. The file has a " + bomEncoding
                        + " byte order mark, but its XML declaration specifies " + declared + "." + recovery;
            }
            encoding = StringUtils.defaultIfBlank(declared, bomEncoding);
        }
        return "Cannot read '" + name + "' as "
                + StringUtils.defaultIfBlank(encoding, StandardCharsets.UTF_8.name()) + "." + recovery;
    }

    private static String extractDeclaredXmlEncoding(byte[] bytes) {
        int prefixLength = Math.min(bytes.length, 256);
        String prefix = new String(bytes, 0, prefixLength, StandardCharsets.ISO_8859_1);
        var matcher = org.apache.commons.io.input.XmlStreamReader.ENCODING_PATTERN.matcher(prefix);
        if (matcher.find()) {
            String value = matcher.group(1);
            if (value != null && value.length() >= 2) {
                return value.substring(1, value.length() - 1);
            }
        }
        return null;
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

    private void selectGraphqlRoot(List<SpecificationSource> sources) {
        var parserSources = sources.stream()
                .map(source -> new org.qubership.integration.platform.parsers.SpecificationSource(
                        source.getName(), source.getSource(), source.isMainSource()))
                .toList();
        try {
            String root = GraphqlSpecificationParser.selectUploadRoot(parserSources, graphqlParserOptions);
            sources.forEach(source -> source.setMainSource(root.equals(source.getName())));
        } catch (SpecificationParserException | IllegalArgumentException e) {
            throw new SpecificationImportException(e.getMessage(), e);
        }
    }

    private void onImportSpecificationTaskComplete(String importId, Throwable cause, String additionalMessage) {
        String errorMessage = null;
        String stackTrace = null;
        boolean business = false;
        if (nonNull(cause)) {
            errorMessage = cause.getMessage();
            if (cause instanceof CatalogRuntimeException catalogRuntimeException
                    && catalogRuntimeException.getOriginalException() != null) {
                String detail = catalogRuntimeException.getOriginalException().getMessage();
                if (StringUtils.isNotBlank(detail) && !detail.equals(errorMessage)) {
                    errorMessage = StringUtils.isBlank(errorMessage) ? detail
                            : StringUtils.removeEnd(errorMessage, ".") + ". " + detail;
                }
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
                log.error("Specification import {} failed: {}", importId, errorMessage, cause);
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

