package org.qubership.integration.platform.runtime.catalog.rest.v1.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.LogLoggingLevel;
import org.qubership.integration.platform.chain.model.runtimecfg.LogPayload;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionLogDetails;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulCasConflictException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulException;
import org.qubership.integration.platform.runtime.catalog.exception.GlobalExceptionHandler;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.model.deployment.properties.DeploymentRuntimeProperties;
import org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.runtimecfg.ChainLoggingPropertiesSetMapperImpl;
import org.qubership.integration.platform.runtime.catalog.model.mapper.mapping.runtimecfg.DeploymentRuntimePropertiesMapperImpl;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig({LoggingPropertiesController.class, ChainLoggingPropertiesSetMapperImpl.class,
    DeploymentRuntimePropertiesMapperImpl.class})
class LoggingPropertiesControllerTest {
    private static final String PATH = "/v1/chains/{chainId}/properties/logging";
    private static final String CHAIN_ID = "orders";

    @MockitoBean
    private ChainRuntimeConfigurationService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp(@Autowired LoggingPropertiesController controller) {
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
            .setMessageConverters(new JacksonJsonHttpMessageConverter(new MapperAutoConfiguration().primaryObjectMapper()))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void returnsLoggingDefaultsAndOmitsAMaskingOnlyOverride() throws Exception {
        var fallback = ChainRuntimeConfigurationImpl.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.OFF).logLoggingLevel(LogLoggingLevel.ERROR)
            .logPayload(Set.of(LogPayload.HEADERS)).sessionLogDetails(SessionLogDetails.OFF)
            .dptEventsEnabled(false).maskingEnabled(true).build();
        when(service.getRuntimeConfigurations(CHAIN_ID)).thenReturn(ChainRuntimeConfigurations.builder()
            .fallbackDefault(fallback)
            .consulDefault(fallback.toBuilder().sessionsLoggingLevel(SessionsLoggingLevel.INFO).build())
            .custom(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(new MaskedFieldImpl("token"))).build())
            .build());

        mockMvc.perform(get(PATH, CHAIN_ID))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.fallbackDefault.sessionsLoggingLevel").value("OFF"))
            .andExpect(jsonPath("$.fallbackDefault.maskingEnabled").value(true))
            .andExpect(jsonPath("$.consulDefault.sessionsLoggingLevel").value("INFO"))
            .andExpect(jsonPath("$.custom").doesNotExist());
    }

    @Test
    void savesLegacyLoggingSettingsThroughTheCatalogAlias() throws Exception {
        mockMvc.perform(post("/api/v1/cip/catalog/chains/{chainId}/properties/logging", CHAIN_ID)
                .contentType(MediaType.APPLICATION_JSON).content("""
                    {"sessionsLoggingLevel":"DEBUG","logLoggingLevel":"INFO","sessionLogDetails":"FULL",
                     "logPayload":["BODY"],"dptEventsEnabled":true,"maskingEnabled":true}
                    """))
            .andExpect(status().isOk())
            .andExpect(content().string(""));

        var request = ArgumentCaptor.forClass(DeploymentRuntimeProperties.class);
        verify(service).updateLoggingSettings(eq(CHAIN_ID), request.capture());
        var saved = request.getValue();
        assertThat(saved.getSessionsLoggingLevel()).isEqualTo(SessionsLoggingLevel.DEBUG);
        assertThat(saved.getLogLoggingLevel()).isEqualTo(LogLoggingLevel.INFO);
        assertThat(saved.getSessionLogDetails()).isEqualTo(SessionLogDetails.FULL);
        assertThat(saved.getLogPayload()).containsExactly(LogPayload.BODY);
        assertThat(saved.isDptEventsEnabled()).isTrue();
        assertThat(saved.isMaskingEnabled()).isTrue();
    }

    @Test
    void returnsConflictWhenTheConfigurationChangesDuringRemoval() throws Exception {
        doThrow(new ConsulCasConflictException("Configuration changed")).when(service).removeLoggingSettings(CHAIN_ID);

        mockMvc.perform(delete(PATH, CHAIN_ID).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.errorMessage").value("Configuration changed"));
    }

    @Test
    void returnsServerErrorWhenConsulFailsDuringRemoval() throws Exception {
        doThrow(new ConsulException("Unexpected response")).when(service).removeLoggingSettings(CHAIN_ID);

        mockMvc.perform(delete(PATH, CHAIN_ID))
            .andExpect(status().isInternalServerError());
    }

    @Test
    void removesTheChainsLoggingOverride() throws Exception {
        mockMvc.perform(delete(PATH, CHAIN_ID))
            .andExpect(status().isNoContent())
            .andExpect(content().string(""));

        verify(service).removeLoggingSettings(CHAIN_ID);
    }
}
