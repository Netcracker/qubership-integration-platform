package org.qubership.integration.platform.runtime.catalog.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ElementHelperService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemModelServiceTest {

    private static final String MODEL_ID = "group-1-1.0.0";

    @Mock
    private SystemModelRepository systemModelRepository;
    @Mock
    private ElementHelperService elementHelperService;
    @Mock
    private ActionsLogService actionLogger;

    @InjectMocks
    private SystemModelService systemModelService;

    @ParameterizedTest
    @ValueSource(strings = {"version", "group", "service"})
    void allowsReplacingAnOwnerOnlyWhenThePackageCanDeleteIt(String deletedEntity) {
        IntegrationSystem service = IntegrationSystem.builder().id("prior-service").build();
        SpecificationGroup group = SpecificationGroup.builder().id("previous").system(service).build();
        SystemModel model = SystemModel.builder().id(MODEL_ID).build();
        group.addSystemModel(model);
        when(systemModelRepository.findAllWithOwnersByIdIn(List.of(MODEL_ID))).thenReturn(List.of(model));
        Set<String> chains = Set.of("removed-chain");
        SystemModelService.ImportDeletions deletions = new SystemModelService.ImportDeletions(chains,
                deletedEntity.equals("version") ? Set.of(MODEL_ID) : Set.of(),
                deletedEntity.equals("group") ? Set.of(group.getId()) : Set.of(),
                deletedEntity.equals("service") ? Set.of(service.getId()) : Set.of());
        if (deletedEntity.equals("service")) {
            when(elementHelperService.isSystemUsedByElement(service.getId(), chains)).thenReturn(false, true);
        } else {
            String groupReference = deletedEntity.equals("group") ? group.getId() : null;
            when(elementHelperService.isSpecificationUsedByElement(groupReference, List.of(model), chains))
                    .thenReturn(false, true);
        }

        Map<String, String> owners = Map.of(MODEL_ID, "replacement");
        assertThat(systemModelService.findArchiveOwnershipConflict(owners, deletions)).isEmpty();
        SystemModelService.ArchiveOwnershipConflict conflict = systemModelService.findArchiveOwnershipConflict(owners, deletions).orElseThrow();
        assertThat(conflict.apiId()).isEqualTo(MODEL_ID);
        assertThat(conflict.message()).contains(MODEL_ID, "previous", "replacement");
        verify(systemModelRepository, never()).delete(any(SystemModel.class));
    }

    @Test
    void checksArchiveOwnersAcrossGroupsInOneBatch() {
        SpecificationGroup existingGroup = SpecificationGroup.builder().id("existing").build();
        SystemModel model = SystemModel.builder().id("orders-v2").build();
        existingGroup.addSystemModel(model);
        Map<String, String> selected = new LinkedHashMap<String, String>();
        for (int group = 0; group < 48; group++) {
            selected.put("archived-" + group, "group-" + group);
        }
        selected.put(model.getId(), "replacement");
        when(systemModelRepository.findAllWithOwnersByIdIn(any())).thenReturn(List.of(model));

        SystemModelService.ArchiveOwnershipConflict conflict = systemModelService.findArchiveOwnershipConflict(selected, null).orElseThrow();

        assertThat(conflict.apiId()).isEqualTo(model.getId());
        assertThat(conflict.message()).contains("orders-v2", "existing", "replacement");
        verify(systemModelRepository).findAllWithOwnersByIdIn(List.copyOf(selected.keySet()));
    }

    @Test
    @DisplayName("deleteSystemModelByIdIfExists unlinks the specification from its group")
    void deleteSystemModelByIdIfExistsUnlinksTheSpecificationFromItsGroup() {
        SpecificationGroup group = new SpecificationGroup();
        group.setId("group-1");
        SystemModel model = new SystemModel();
        model.setId(MODEL_ID);
        group.addSystemModel(model);
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.of(model));

        Optional<SystemModel> deleted = systemModelService.deleteSystemModelByIdIfExists(MODEL_ID);

        assertThat(deleted).contains(model);
        assertThat(group.getSystemModels())
                .as("a model left in the group's collection is re-persisted by the cascade")
                .isEmpty();
        verify(elementHelperService).isSpecificationUsedByElement(null, List.of(model));
        verify(systemModelRepository).delete(model);
    }

    @Test
    @DisplayName("deleteSystemModelByIdIfExists does nothing when the specification is gone")
    void deleteSystemModelByIdIfExistsDoesNothingWhenTheSpecificationIsGone() {
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.empty());

        assertThat(systemModelService.deleteSystemModelByIdIfExists(MODEL_ID)).isEmpty();

        verify(systemModelRepository, never()).delete(any(SystemModel.class));
    }
}
