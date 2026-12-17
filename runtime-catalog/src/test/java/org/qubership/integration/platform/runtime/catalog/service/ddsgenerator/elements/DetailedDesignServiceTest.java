package org.qubership.integration.platform.runtime.catalog.service.ddsgenerator.elements;

import com.vladsch.flexmark.formatter.Formatter;
import com.vladsch.flexmark.parser.Parser;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.model.designgenerator.DiagramMode;
import org.qubership.integration.platform.runtime.catalog.model.designgenerator.ElementsSequenceDiagram;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.DetailedDesignTemplate;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.DetailedDesignTemplateRepository;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.OperationService;
import org.qubership.integration.platform.runtime.catalog.service.SystemModelService;
import org.qubership.integration.platform.runtime.catalog.service.designgenerator.DesignGeneratorService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DetailedDesignServiceTest {

    @Mock
    private ChainFinderService chainFinderService;
    @Mock
    private SystemModelService systemModelService;
    @Mock
    private OperationService operationService;
    @Mock
    private ActionsLogService actionsLogService;
    @Mock
    private DesignGeneratorService designGeneratorService;
    @Mock
    private ChainRuntimeConfigurationService configurationService;
    @Mock
    private DetailedDesignTemplateRepository repository;

    private DetailedDesignService service;
    private final ChainRuntimeConfigurations configurations = new ChainRuntimeConfigurations();

    @BeforeEach
    void setUp() throws Exception {
        service = new DetailedDesignService(chainFinderService, systemModelService, operationService, actionsLogService,
                new TemplateDataBuilder(List.of(), designGeneratorService, configurationService), repository,
                Parser.builder().build(), Formatter.builder().build());
        Chain chain = Chain.builder().id("chain-1").name("Orders").elements(List.of()).build();
        when(chainFinderService.findById("chain-1")).thenReturn(chain);
        when(designGeneratorService.generateChainSequenceDiagram("chain-1", List.of(DiagramMode.SIMPLE)))
                .thenReturn(Map.of(DiagramMode.SIMPLE, ElementsSequenceDiagram.builder().diagramSources(Map.of()).build()));
        when(configurationService.getRuntimeConfigurations("chain-1")).thenReturn(configurations);
    }

    @Test
    void rendersChainMasksInsteadOfConsulDefaults() throws Exception {
        configurations.setCustom(ChainRuntimeConfigurationImpl.builder()
                .maskedFields(List.of(new MaskedFieldImpl("account"), new MaskedFieldImpl("token"))).build());

        assertThat(renderMaskedFields()).isEqualTo("Fields: account token");
    }

    @Test
    void inheritsConsulMasksWhenTheChainOverridesOnlyLogging() throws Exception {
        configurations.setCustom(ChainRuntimeConfigurationImpl.builder().maskingEnabled(true).build());

        assertThat(renderMaskedFields()).isEqualTo("Fields: password");
    }

    @Test
    void clearsInheritedMasksForAnExplicitlyEmptyList() throws Exception {
        configurations.setCustom(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of()).build());

        assertThat(renderMaskedFields()).isEqualTo("Fields:");
    }

    private String renderMaskedFields() throws Exception {
        configurations.setConsulDefault(ChainRuntimeConfigurationImpl.builder()
                .maskedFields(List.of(new MaskedFieldImpl("password"))).build());
        stored("masking", "Fields:<#list chain.masking.fields as field> ${field.name}</#list>");
        return service.buildChainDetailedDesign("chain-1", "masking").getDocument().strip();
    }

    @Test
    void buildChainDetailedDesignRendersTheStoredContent() throws Exception {
        stored("custom", "# ${chain.name}\n");

        assertThat(service.buildChainDetailedDesign("chain-1", "custom").getDocument()).startsWith("# Orders");
    }

    @Test
    void buildChainDetailedDesignResolvesAnIncludeFromTheStore() throws Exception {
        stored("outer", "<#include \"part\">");
        stored("part", "# Part\n");

        assertThat(service.buildChainDetailedDesign("chain-1", "outer").getDocument()).startsWith("# Part");
    }

    @Test
    void buildChainDetailedDesignResolvesAnIncludeAgainOnEveryRender() throws Exception {
        stored("outer", "<#include \"part\">");
        stored("part", "# Part\n");
        service.buildChainDetailedDesign("chain-1", "outer");

        stored("part", "# Recreated\n");

        assertThat(service.buildChainDetailedDesign("chain-1", "outer").getDocument()).startsWith("# Recreated");
    }

    @Test
    void buildChainDetailedDesignThrowsNotFoundWhenTheTemplateIsGone() {
        when(repository.findById("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.buildChainDetailedDesign("chain-1", "ghost"))
                .isInstanceOf(EntityNotFoundException.class);
    }

    private void stored(String id, String content) {
        when(repository.findById(id)).thenReturn(Optional.of(
                DetailedDesignTemplate.builder().id(id).name(id).content(content).build()));
    }
}
