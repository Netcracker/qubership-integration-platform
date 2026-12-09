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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.parsers.Parser;
import org.qubership.integration.platform.parsers.SpecificationParser;
import org.qubership.integration.platform.parsers.SpecificationSource;
import org.qubership.integration.platform.parsers.model.ParsedSystemModel;
import org.qubership.integration.platform.parsers.model.ParsedSystemModelImpl;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarIdException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.SpecificationSimilarVersionException;
import org.qubership.integration.platform.runtime.catalog.persistence.TransactionHandler;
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

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OperationParserServiceSystemModelIdentityTest {

    private static final String PARSER_NAME = "identity-reproducer";
    private static final String GROUP_ID = "89cc710d-fde6-4b36-8605-c1464fa896cc";
    private static final String DECLARED_VERSION = "petstore-1.0.7";
    private static final String SYSTEM_MODEL_ID = GROUP_ID + "-" + DECLARED_VERSION;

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
    private final Map<String, SystemModel> persistenceContext = new HashMap<>();

    private OperationParserService service;
    private SpecificationGroup specificationGroup;

    @BeforeEach
    void setUp() {
        specificationGroup = SpecificationGroup.builder().id(GROUP_ID).build();
        specificationGroup.setName("petstore");

        service = new OperationParserService(
                new OperationSchemaExtractor(List.of(new DeclaredVersionParser())),
                entityManager,
                systemModelRepository,
                new ImportedOperationIds(operationRepository),
                specificationGroupRepository,
                systemModelBaseService,
                actionLogger,
                transactionHandler,
                environmentBaseService);
    }

    @Test
    @DisplayName("parse keeps one SystemModel instance per id in the group's cascade collection")
    void parseKeepsOneSystemModelInstancePerIdInTheGroupCollection() throws Exception {
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of());
        doAnswer(invocation -> {
            SystemModel argument = invocation.getArgument(0);
            persistenceContext.put(argument.getId(), argument);
            return null;
        }).when(entityManager).persist(any(SystemModel.class));

        CompletableFuture<SystemModel> future = service.parse(
                PARSER_NAME, GROUP_ID, List.of(), null, Set.of(), message -> { });
        SystemModel persisted = future.get();

        List<SystemModel> modelsInGroup = specificationGroup.getSystemModels();
        assertThat(modelsInGroup).hasSize(1);
        assertThat(modelsInGroup.get(0))
                .as("The model reachable through the group's cascade collection must be the same "
                        + "instance the session manages for id %s; a second instance makes the flush "
                        + "cascade throw NonUniqueObjectException.", SYSTEM_MODEL_ID)
                .isSameAs(persisted)
                .isSameAs(persistenceContext.get(SYSTEM_MODEL_ID));
    }

    @Test
    @DisplayName("parse rejects a specification whose declared version already exists")
    void parseRejectsADuplicateDeclaredVersion() {
        SystemModel existing = SystemModel.builder().id(SYSTEM_MODEL_ID).version(DECLARED_VERSION).build();
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of(existing));

        CompletableFuture<SystemModel> future = service.parse(
                PARSER_NAME, GROUP_ID, List.of(), null, Set.of(), message -> { });

        assertThatThrownBy(future::get)
                .hasCauseInstanceOf(SpecificationSimilarVersionException.class);
        assertThat(specificationGroup.getSystemModels()).isEmpty();
        verifyNoInteractions(environmentBaseService, systemModelRepository, entityManager);
    }

    @Test
    @DisplayName("parse rejects a specification whose version matches a historical model name")
    void parseRejectsADuplicateHistoricalModelName() {
        SystemModel historical = SystemModel.builder().id("legacy-id").build();
        historical.setName(DECLARED_VERSION);
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of(historical));

        CompletableFuture<SystemModel> future = service.parse(
                PARSER_NAME, GROUP_ID, List.of(), null, Set.of(), message -> { });

        assertThatThrownBy(future::get)
                .hasCauseInstanceOf(SpecificationSimilarVersionException.class);
        assertThat(specificationGroup.getSystemModels()).isEmpty();
        verifyNoInteractions(environmentBaseService, systemModelRepository, entityManager);
    }

    @Test
    @DisplayName("parse rejects a specification whose id already exists in the system")
    void parseRejectsADuplicateSystemModelId() {
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID))
                .thenReturn(List.of());

        CompletableFuture<SystemModel> future = service.parse(
                PARSER_NAME, GROUP_ID, List.of(), null, Set.of(SYSTEM_MODEL_ID), message -> { });

        assertThatThrownBy(future::get)
                .hasCauseInstanceOf(SpecificationSimilarIdException.class);
        assertThat(specificationGroup.getSystemModels()).isEmpty();
    }

    @Test
    @DisplayName("parse locks each candidate SystemModel id before checking existence")
    void parseLocksCandidateSystemModelIdsBeforeExistsById() throws Exception {
        String fallbackId = SYSTEM_MODEL_ID + "-2";
        when(specificationGroupRepository.findByIdForUpdate(GROUP_ID)).thenReturn(Optional.of(specificationGroup));
        when(systemModelBaseService.getSystemModelsBySpecificationGroupId(GROUP_ID)).thenReturn(List.of());
        when(systemModelRepository.existsById(SYSTEM_MODEL_ID)).thenReturn(true);
        when(systemModelRepository.existsById(fallbackId)).thenReturn(false);

        SystemModel result = service.parse(PARSER_NAME, GROUP_ID, List.of(), null, Set.of(), message -> { }).get();

        assertThat(result.getId()).isEqualTo(fallbackId);
        InOrder order = inOrder(systemModelRepository);
        order.verify(systemModelRepository).lockSourceImportId(SYSTEM_MODEL_ID);
        order.verify(systemModelRepository).existsById(SYSTEM_MODEL_ID);
        order.verify(systemModelRepository).lockSourceImportId(fallbackId);
        order.verify(systemModelRepository).existsById(fallbackId);
    }

    @Parser(PARSER_NAME)
    private static final class DeclaredVersionParser implements SpecificationParser {

        @Override
        public ParsedSystemModel parseSpecification(String groupId,
                                                    Collection<SpecificationSource> sources,
                                                    Consumer<String> messageHandler) {
            return ParsedSystemModelImpl.builder()
                    .description("Pet Store service")
                    .version(DECLARED_VERSION)
                    .build();
        }
    }
}
