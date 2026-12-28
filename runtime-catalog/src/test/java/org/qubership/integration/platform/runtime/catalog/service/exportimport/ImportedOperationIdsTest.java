package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainElementExternalEntity;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Operation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.operations.OperationRepository.OperationOwner;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.library.constants.CamelOptions.MODEL_ID;
import static org.qubership.integration.platform.library.constants.CamelOptions.OPERATION_ID;

@ExtendWith(MockitoExtension.class)
class ImportedOperationIdsTest {
    private static final String API_ID = "payment-v2";
    private static final String OPERATION = "get-payment";
    private static final String REPLACEMENT = "4dcc8df9-ff94-3fe2-a5b8-a1602ad19db4";

    @Mock
    OperationRepository repository;

    @InjectMocks
    ImportedOperationIds ids;

    @Test
    void keepsFreeIdsAndRemapsACollision() {
        SystemModel model = api(API_ID, OPERATION, "list-payments");
        when(repository.findExistingIds(anyCollection())).thenReturn(Set.of(OPERATION));

        ids.allocate(List.of(model));

        assertEquals(List.of(REPLACEMENT, "list-payments"), operationIds(model));
    }

    @Test
    void assignsDifferentIdsWhenTwoApisInOneArchiveShareAnOperationId() {
        SystemModel first = api("payment-v1", OPERATION);
        SystemModel second = api(API_ID, OPERATION);

        ids.allocate(List.of(first, second));

        assertAll(
                () -> assertEquals(List.of(OPERATION), operationIds(first)),
                () -> assertEquals(List.of(REPLACEMENT), operationIds(second))
        );
    }

    @Test
    void rejectsDuplicateIdsWithinOneApi() {
        List<SystemModel> models = List.of(api(API_ID, OPERATION, OPERATION));

        assertThrows(IllegalArgumentException.class, () -> ids.allocate(models));
    }

    @Test
    void rejectsReplacementAlreadyUsedInTheCatalog() {
        List<SystemModel> models = List.of(api(API_ID, OPERATION));
        when(repository.findExistingIds(anyCollection())).thenReturn(Set.of(OPERATION, REPLACEMENT));

        assertThrows(IllegalArgumentException.class, () -> ids.allocate(models));
    }

    @Test
    void rejectsReplacementReservedByAnotherOperationInTheArchive() {
        List<SystemModel> models = List.of(api(API_ID, OPERATION), api("payment-v3", REPLACEMENT));
        when(repository.findExistingIds(anyCollection())).thenReturn(Set.of(OPERATION));

        assertThrows(IllegalArgumentException.class, () -> ids.allocate(models));
    }

    @Test
    void restoresRemappedOperationInsideNestedChainElement() {
        ChainElementExternalEntity kept = link("payment-v1", OPERATION);
        ChainElementExternalEntity restored = link(API_ID, OPERATION);
        ChainElementExternalEntity parent = ChainElementExternalEntity.builder().children(List.of(restored)).build();
        when(repository.findOwnersByIds(anyCollection())).thenReturn(List.of(
                new Owner(OPERATION, "payment-v1"),
                new Owner(REPLACEMENT, API_ID)
        ));

        Set<String> changed = ids.restoreChainLinks(List.of(kept, parent));

        assertAll(
                () -> assertEquals(Set.of(REPLACEMENT), changed),
                () -> assertEquals(OPERATION, kept.getProperties().get(OPERATION_ID)),
                () -> assertEquals(REPLACEMENT, restored.getProperties().get(OPERATION_ID))
        );
    }

    @Test
    void usesOriginalIdWhenTheDestinationDidNotNeedToRemapIt() {
        ChainElementExternalEntity restored = link(API_ID, REPLACEMENT);
        ChainElementExternalEntity missing = link(API_ID, "missing");
        when(repository.findOwnersByModelIds(Set.of(API_ID))).thenReturn(List.of(new Owner(OPERATION, API_ID)));

        Set<String> changed = ids.restoreChainLinks(List.of(restored, missing));

        assertAll(
                () -> assertEquals(Set.of(OPERATION), changed),
                () -> assertEquals(OPERATION, restored.getProperties().get(OPERATION_ID)),
                () -> assertEquals("missing", missing.getProperties().get(OPERATION_ID))
        );
    }

    @Test
    void locksCandidateOperationIdsBeforeCheckingExistingIds() {
        SystemModel model = api(API_ID, OPERATION);
        when(repository.findExistingIds(anyCollection())).thenReturn(Set.of());

        ids.allocate(List.of(model));

        InOrder order = inOrder(repository);
        order.verify(repository).lockImportIds(any(String[].class));
        order.verify(repository).findExistingIds(anyCollection());
    }

    @Test
    void skipsElementsWithoutAnApiOperationReference() {
        List<ChainElementExternalEntity> elements = List.of(
                ChainElementExternalEntity.builder().properties(null).children(null).build(),
                ChainElementExternalEntity.builder().properties(Map.of(MODEL_ID, API_ID)).build()
        );

        assertEquals(Set.of(), ids.restoreChainLinks(elements));
        verifyNoInteractions(repository);
    }

    private static SystemModel api(String id, String... operationIds) {
        SystemModel model = SystemModel.builder().id(id).api(true).build();
        for (String operationId : operationIds) {
            model.getOperations().add(Operation.builder().id(operationId).systemModel(model).build());
        }
        return model;
    }

    private static List<String> operationIds(SystemModel model) {
        return model.getOperations().stream().map(Operation::getId).toList();
    }

    private static ChainElementExternalEntity link(String modelId, String operationId) {
        return ChainElementExternalEntity.builder()
                .properties(new HashMap<>(Map.of(MODEL_ID, modelId, OPERATION_ID, operationId)))
                .build();
    }

    private record Owner(String id, String modelId) implements OperationOwner {
        @Override
        public String getId() {
            return id;
        }

        @Override
        public String getModelId() {
            return modelId;
        }
    }
}
