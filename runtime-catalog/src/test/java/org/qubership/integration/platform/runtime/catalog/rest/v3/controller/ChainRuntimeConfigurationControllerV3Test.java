package org.qubership.integration.platform.runtime.catalog.rest.v3.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.ChainRuntimeConfigurationMapperImpl;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.ChainRuntimeConfigurationsMapperImpl;
import org.qubership.integration.platform.runtime.catalog.rest.v3.mapper.MaskedFieldMapperImpl;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig({ChainRuntimeConfigurationControllerV3.class, ChainRuntimeConfigurationsMapperImpl.class,
    ChainRuntimeConfigurationMapperImpl.class, MaskedFieldMapperImpl.class})
class ChainRuntimeConfigurationControllerV3Test {
    private static final String PATH = "/v3/chains/{chainId}/runtime-configuration";
    private static final String CHAIN_ID = "orders";

    @MockitoBean
    private ChainRuntimeConfigurationService service;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp(@Autowired ChainRuntimeConfigurationControllerV3 controller) {
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void returnsFallbackConsulAndCustomSettingsInSeparateLayers() throws Exception {
        when(service.getRuntimeConfigurations(CHAIN_ID)).thenReturn(ChainRuntimeConfigurations.builder()
            .fallbackDefault(ChainRuntimeConfigurationImpl.builder().sessionsLoggingLevel(SessionsLoggingLevel.OFF).build())
            .consulDefault(ChainRuntimeConfigurationImpl.builder().maskingEnabled(true).build())
            .custom(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(new MaskedFieldImpl("token"))).build())
            .build());

        mockMvc.perform(get(PATH, CHAIN_ID).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
            .andExpect(jsonPath("$.fallbackDefault.sessionsLoggingLevel").value("OFF"))
            .andExpect(jsonPath("$.consulDefault.maskingEnabled").value(true))
            .andExpect(jsonPath("$.custom.maskedFields[0].name").value("token"));
    }

    @Test
    void updatesMaskedFieldsAndLoggingSettingsThroughTheApiAlias() throws Exception {
        mockMvc.perform(put("/api/cip" + PATH, CHAIN_ID).contentType(MediaType.APPLICATION_JSON).content("""
            {"sessionsLoggingLevel":"DEBUG","maskingEnabled":false,"maskedFields":[{"name":"password"}]}
            """))
            .andExpect(status().isOk())
            .andExpect(content().string(""));

        verify(service).updateRuntimeConfiguration(CHAIN_ID, ChainRuntimeConfigurationImpl.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.DEBUG)
            .maskingEnabled(false)
            .maskedFields(List.of(new MaskedFieldImpl("password")))
            .build());
    }

    @Test
    void passesAnEmptyOverrideToTheServiceWhenTheUserRestoresDefaults() throws Exception {
        mockMvc.perform(put(PATH, CHAIN_ID).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isOk());

        verify(service).updateRuntimeConfiguration(CHAIN_ID, new ChainRuntimeConfigurationImpl());
    }
}
