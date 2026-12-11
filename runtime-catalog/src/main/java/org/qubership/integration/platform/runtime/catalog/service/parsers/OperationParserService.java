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

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.runtime.catalog.context.RequestIdContext;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationImportException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarIdException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarVersionException;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.model.system.SystemModelSource;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.AbstractSystemEntity;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SpecificationGroupRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.EnvironmentBaseService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelBaseService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.ImportedOperationIds;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.services.SystemEntitySeam;
import org.qubership.integration.platform.runtime.catalog.service.extractor.OperationSchemaExtractor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@Slf4j
public class OperationParserService {

    private static final String SWAGGER_PARSER = "swagger";
    private static final String SOAP_PARSER = "soap";
    private static final String ASYNCAPI_PARSER = "asyncapi";
    private static final Pattern VERSION_IN_FILENAME = Pattern.compile("(?:^|\\D)(\\d++\\.\\d++\\.\\d++)");

    private final OperationSchemaExtractor schemaExtractor;
    private final EntityManager entityManager;
    private final SystemModelRepository systemModelRepository;
    private final ImportedOperationIds importedOperationIds;
    private final SpecificationGroupRepository specificationGroupRepository;
    private final SystemModelBaseService systemModelBaseService;
    private final ActionsLogService actionLogger;
    private final TransactionHandler transactionHandler;
    private final EnvironmentBaseService environmentBaseService;

    @Autowired
    public OperationParserService(OperationSchemaExtractor schemaExtractor,
                                  EntityManager entityManager,
                                  SystemModelRepository systemModelRepository,
                                  ImportedOperationIds importedOperationIds,
                                  SpecificationGroupRepository specificationGroupRepository,
                                  SystemModelBaseService systemModelBaseService,
                                  ActionsLogService actionLogger,
                                  TransactionHandler transactionHandler,
                                  @Lazy EnvironmentBaseService environmentBaseService) {
        this.schemaExtractor = schemaExtractor;
        this.entityManager = entityManager;
        this.systemModelRepository = systemModelRepository;
        this.importedOperationIds = importedOperationIds;
        this.specificationGroupRepository = specificationGroupRepository;
        this.systemModelBaseService = systemModelBaseService;
        this.actionLogger = actionLogger;
        this.transactionHandler = transactionHandler;
        this.environmentBaseService = environmentBaseService;
    }

    /**
     * Reconciles the parsed environments against the owning system for protocols that declare any.
     * WSDL takes only valid URLs on an EXTERNAL system; Swagger follows its per-protocol rules;
     * AsyncAPI feeds the shared reconcile path. GraphQL and gRPC declare no environments, so they
     * are a no-op. Unexpected failures surface as a {@link SpecificationImportException}, matching
     * how the former per-protocol parsers reported them.
     */
    private void resolveEnvironments(String parserName,
                                     ParsedSystemModel parsedSystemModel,
                                     SpecificationGroup specificationGroup,
                                     Consumer<String> messageHandler) {
        IntegrationSystem system = specificationGroup.getSystem();
        try {
            switch (parserName) {
                case SWAGGER_PARSER -> environmentBaseService.resolveSwaggerEnvironments(
                        parsedSystemModel.getEnvironments(), specificationGroup);
                case SOAP_PARSER -> environmentBaseService.resolveWsdlEnvironments(
                        parsedSystemModel.getEnvironments(), system, messageHandler);
                case ASYNCAPI_PARSER -> environmentBaseService.resolveEnvironments(
                        parsedSystemModel.getEnvironments(), system, system.getProtocol(), messageHandler);
                default -> {
                    // GraphQL and gRPC declare no environments; nothing to reconcile.
                }
            }
        } catch (SpecificationImportException e) {
            throw e;
        } catch (Exception e) {
            throw new SpecificationImportException(SpecificationParser.SPECIFICATION_FILE_PROCESSING_ERROR, e);
        }
    }

    /**
     * Imports a specification asynchronously. A supplied protocol identifies a native upload, whose
     * protocol assignment, API, and compiled library commit together. With a null protocol,
     * the caller compiles the library after this method saves the API.
     */
    public CompletableFuture<SystemModel> parse(String parserName,
                                                String specificationGroupId,
                                                Collection<SpecificationSource> specificationSources,
                                                OperationProtocol protocol,
                                                Set<String> oldSystemModelsIds,
                                                Consumer<String> messageHandler) {
        String requestId = RequestIdContext.get();
        return CompletableFuture.supplyAsync(() -> {
            RequestIdContext.set(requestId);
            ParsedSystemModel parsedSystemModel =
                    schemaExtractor.parse(parserName, specificationGroupId, specificationSources, messageHandler);
            String rootSourceName = parsedSystemModel.getRootSourceName();
            if (rootSourceName != null) {
                specificationSources.forEach(source -> source.setMainSource(rootSourceName.equals(source.getName())));
            }
            String declaredVersion = StringUtils.isNotBlank(parsedSystemModel.getVersion())
                    ? parsedSystemModel.getVersion() : protocol == null ? null : sourceVersion(specificationSources);
            if (protocol == OperationProtocol.GRPC && declaredVersion != null) {
                checkSimilarVersions(systemModelBaseService.getSystemModelsBySpecificationGroupId(specificationGroupId), declaredVersion);
            }
            byte[] grpcLibrary = protocol == OperationProtocol.GRPC
                    ? systemModelBaseService.compileGrpcLibraryForUpload(specificationGroupId, specificationSources) : null;

            return transactionHandler.supplyInNewTransaction(() -> {
                SpecificationGroup specificationGroup = specificationGroupRepository.findByIdForUpdate(specificationGroupId)
                        .orElseThrow(() -> new EntityNotFoundException("Cannot find specification group '" + specificationGroupId + "'"));
                if (protocol != null) {
                    assignUploadProtocol(specificationGroup.getSystem(), protocol);
                }
                List<SystemModel> existingModels =
                        systemModelBaseService.getSystemModelsBySpecificationGroupId(specificationGroupId);
                String version = declaredVersion == null ? generateVersion(existingModels) : declaredVersion;
                SystemModel systemModel = buildSystemModel(
                        parsedSystemModel, specificationGroup, existingModels, version, oldSystemModelsIds, messageHandler);

                resolveEnvironments(parserName, parsedSystemModel, specificationGroup, messageHandler);

                specificationSources.forEach(systemModel::addProvidedSpecificationSource);
                if (protocol != null) {
                    systemModel.setSpecificationGroup(specificationGroup);
                    if (protocol == OperationProtocol.GRPC) {
                        systemModelBaseService.attachCompiledLibrary(systemModel, grpcLibrary);
                    } else {
                        systemModelBaseService.patchModelWithCompiledLibrary(systemModel);
                    }
                }
                specificationGroup.addSystemModel(systemModel);
                // Insert the new model and its children so an ID collision cannot update an existing API.
                entityManager.persist(systemModel);

                logSystemModelAction(systemModel, specificationGroup, LogOperation.CREATE);
                return systemModel;
            });
        });
    }

    private void assignUploadProtocol(IntegrationSystem system, OperationProtocol protocol) {
        // Lock and refresh the service before checking or assigning its protocol so concurrent
        // uploads and archive imports share the same transactional decision boundary.
        entityManager.lock(system, LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(system);
        OperationProtocol current = system.getProtocol();
        if (current == null) {
            system.setProtocol(protocol);
        } else if (current != protocol) {
            throw new SpecificationImportException(
                    "Service " + system.getId() + " uses " + current + ". These files use " + protocol
                            + ". Upload " + indefiniteArticle(current) + " " + current
                            + " definition or select a service that uses " + protocol + ".");
        }
    }

    private static String indefiniteArticle(OperationProtocol protocol) {
        return protocol == OperationProtocol.HTTP || protocol == OperationProtocol.AMQP ? "an" : "a";
    }

    private SystemModel buildSystemModel(ParsedSystemModel parsedSystemModel,
                                         SpecificationGroup specificationGroup,
                                         List<SystemModel> existingModels,
                                         String version,
                                         Set<String> oldSystemModelsIds,
                                         Consumer<String> messageHandler) {
        String groupId = specificationGroup.getId();
        checkSimilarVersions(existingModels, version);

        String preferredId = buildId(groupId, version);
        checkSpecId(oldSystemModelsIds, preferredId);
        String systemModelId = preferredId;
        for (int suffix = 2; ; suffix++) {
            systemModelRepository.lockSourceImportId(systemModelId);
            if (!systemModelRepository.existsById(systemModelId)) {
                break;
            }
            systemModelId = buildId(preferredId, String.valueOf(suffix));
        }

        SystemModel systemModel = SystemModel.builder().id(systemModelId).build();
        systemModel.setName(version);
        systemModel.setVersion(version);
        systemModel.setDescription(parsedSystemModel.getDescription());
        systemModel.setSource(SystemModelSource.MANUAL);
        systemModel.setApi(true);

        Set<String> operationIds = new HashSet<>();
        Consumer<String> onDuplicate = messageHandler.andThen(log::warn);
        parsedSystemModel.getOperations().forEach(parsedOperation -> {
            Operation operation = SystemEntitySeam.toPersistenceOperation(parsedOperation);
            operation.setId(OperationIds.allocate(systemModel.getId(), operation.getName(), operationIds, onDuplicate));
            operation.setRequestSchema(null);
            operation.setResponseSchemas(null);
            systemModel.addProvidedOperation(operation);
        });
        importedOperationIds.allocate(List.of(systemModel));
        return systemModel;
    }

    private static String sourceVersion(Collection<SpecificationSource> sources) {
        String fileName = sources.stream()
                .filter(SpecificationSource::isMainSource).findFirst()
                .or(() -> sources.stream().findFirst())
                .map(SpecificationSource::getName)
                .map(FilenameUtils::getName)
                .orElse("");
        Matcher version = VERSION_IN_FILENAME.matcher(fileName);
        return version.find() ? version.group(1) : null;
    }

    private String generateVersion(List<SystemModel> models) {
        Set<String> existing = new HashSet<>();
        models.forEach(model -> existing.add(effectiveVersion(model)));
        int sequence = models.size() + 1;
        while (existing.contains(sequence + ".0.0")) {
            sequence++;
        }
        return sequence + ".0.0";
    }

    private void checkSimilarVersions(List<SystemModel> existingModels, String version) {
        boolean duplicate = existingModels.stream()
                .map(OperationParserService::effectiveVersion)
                .anyMatch(version::equals);
        if (duplicate) {
            throw new SpecificationSimilarVersionException(version);
        }
    }

    private static String effectiveVersion(SystemModel model) {
        return StringUtils.isNotBlank(model.getVersion()) ? model.getVersion() : model.getName();
    }

    private String buildId(String parentId, String entityName) {
        return parentId + SpecificationParser.ID_SEPARATOR + entityName;
    }

    private void checkSpecId(Set<String> oldSystemModelsIds, String systemModelId) {
        // skip spec if one already exists (by id) in a system
        if (oldSystemModelsIds.contains(systemModelId)) {
            throw new SpecificationSimilarIdException(systemModelId);
        }
    }

    private void logSystemModelAction(AbstractSystemEntity object, SpecificationGroup parent, LogOperation logOperation) {
        actionLogger.logAction(ActionLog.builder()
                .entityType(EntityType.SPECIFICATION)
                .entityId(object.getId())
                .entityName(object.getName())
                .parentId(parent == null ? null : parent.getId())
                .parentName(parent == null ? null : parent.getName())
                .parentType(parent == null ? null : EntityType.SPECIFICATION_GROUP)
                .operation(logOperation)
                .build());
    }

}
