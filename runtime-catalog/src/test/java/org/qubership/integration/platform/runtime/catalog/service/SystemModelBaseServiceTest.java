package org.qubership.integration.platform.runtime.catalog.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.model.system.OperationProtocol;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationGroup;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SpecificationSource;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.SystemModel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.system.SystemModelRepository;

import org.qubership.integration.platform.util.XmlSourceEncoding;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SystemModelBaseServiceTest {

    private static final String MODEL_ID = "group-1-1.0.0";

    @Mock
    private SystemModelRepository systemModelRepository;
    @Mock
    private ActionsLogService actionLogger;

    @InjectMocks
    private SystemModelBaseService systemModelService;

    @Test
    @DisplayName("delete unlinks the specification from its group before deleting it")
    void deleteUnlinksTheSpecificationFromItsGroup() {
        SpecificationGroup group = new SpecificationGroup();
        group.setId("group-1");
        SystemModel persistedModel = new SystemModel();
        persistedModel.setId(MODEL_ID);
        group.addSystemModel(persistedModel);

        SystemModel detachedModel = new SystemModel();
        detachedModel.setId(MODEL_ID);
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.of(persistedModel));

        systemModelService.delete(detachedModel);

        assertThat(group.getSystemModels())
                .as("a model left in the group's collection is re-persisted by the cascade")
                .isEmpty();
        assertThat(persistedModel.getSpecificationGroup()).isNull();
        verify(systemModelRepository).delete(persistedModel);
    }

    @Test
    @DisplayName("delete removes a specification that belongs to no group")
    void deleteRemovesASpecificationWithNoGroup() {
        SystemModel persistedModel = new SystemModel();
        persistedModel.setId(MODEL_ID);
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.of(persistedModel));

        systemModelService.delete(persistedModel);

        verify(systemModelRepository).delete(persistedModel);
    }

    @Test
    @DisplayName("delete does nothing when the specification is already gone")
    void deleteDoesNothingWhenTheSpecificationIsAlreadyGone() {
        SystemModel detachedModel = new SystemModel();
        detachedModel.setId(MODEL_ID);
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.empty());

        systemModelService.delete(detachedModel);

        verify(systemModelRepository, never()).delete(any(SystemModel.class));
    }

    @Test
    void getComposedSystemModelSourceCombinesGraphqlRootAndCompanionsWhileMainSourceStaysRaw() {
        IntegrationSystem system = IntegrationSystem.builder().id("billing").protocol(OperationProtocol.GRAPHQL).build();
        SpecificationGroup group = SpecificationGroup.builder().id("billing-gql").system(system).build();
        SpecificationSource companion = SpecificationSource.builder()
                .name("payments.graphql")
                .isMainSource(false)
                .source("type Payment { id: ID! }\nextend type Query { refunds: [Payment!]! }")
                .build();
        SpecificationSource root = SpecificationSource.builder()
                .name("schema.graphql")
                .isMainSource(true)
                .source("type Query { payment: Payment }")
                .build();
        SystemModel model = SystemModel.builder()
                .id(MODEL_ID)
                .specificationGroup(group)
                .specificationSources(List.of(companion, root))
                .build();
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.of(model));

        String raw = systemModelService.getMainSystemModelSource(MODEL_ID);
        String composed = systemModelService.getComposedSystemModelSource(MODEL_ID);

        assertThat(raw).isEqualTo("type Query { payment: Payment }");
        assertThat(composed).isEqualTo(
                "type Query { payment: Payment }\n\ntype Payment { id: ID! }\nextend type Query { refunds: [Payment!]! }");
    }

    @Test
    void sourceTextDecodesXmlInItsOriginalEncoding() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><description>Caf\u00e9</description>";
        SpecificationSource source = SpecificationSource.builder()
                .name("orders.wsdl")
                .isMainSource(true)
                .source(XmlSourceEncoding.fromBytes(xml.getBytes(StandardCharsets.ISO_8859_1)))
                .build();
        SystemModel model = SystemModel.builder()
                .id(MODEL_ID)
                .specificationSources(List.of(source))
                .build();
        when(systemModelRepository.findById(MODEL_ID)).thenReturn(Optional.of(model));

        assertThat(systemModelService.getMainSystemModelSource(MODEL_ID)).isEqualTo(xml);
    }

}
