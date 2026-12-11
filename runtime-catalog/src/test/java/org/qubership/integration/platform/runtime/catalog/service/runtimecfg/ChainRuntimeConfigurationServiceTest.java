package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChainRuntimeConfigurationServiceTest {
    private static final String SETTINGS_KEY = "/config/test/cip-engine-configurations/runtime-configurations/chains";
    private static final String CHAIN_ID = "chain";

    @Mock
    private ConsulClient consulClient;
    @Mock
    private ChainFinderService chainFinderService;
    @Mock
    private ActionsLogService actionLogger;

    private final ObjectMapper objectMapper = new MapperAutoConfiguration().primaryObjectMapper();
    private ChainRuntimeConfigurationService service;

    @BeforeEach
    void setUp() {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/test");
        keys.setEngineConfigRoot("/cip-engine-configurations");
        keys.setRuntimeConfigurations("/runtime-configurations");
        keys.setChains("/chains");
        service = new ChainRuntimeConfigurationService(chainFinderService, consulClient, objectMapper, actionLogger, keys);
    }

    @ParameterizedTest
    @CsvSource({"debug, DEBUG", "UNKNOWN,"})
    void rejectsInvalidEnumValuesWithoutChangingSharedMapper(String logLevel, SessionsLoggingLevel sharedLevel) throws Exception {
        String json = """
            {"sessionsLoggingLevel":"%s","maskingEnabled":true}
            """.formatted(logLevel);
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(settings(CHAIN_ID, json))));

        service.updateRuntimeConfigurationCache();

        assertTrue(service.getRuntimeConfiguration(CHAIN_ID).isEmpty());
        assertEquals(sharedLevel, objectMapper.readValue(json, ChainRuntimeConfigurationImpl.class).getSessionsLoggingLevel());
    }

    @Test
    void storesAnExplicitlyEmptyMaskedFieldList() {
        when(chainFinderService.findById(CHAIN_ID)).thenReturn(new Chain());
        var configuration = ChainRuntimeConfigurationImpl.builder().maskedFields(List.of()).build();

        service.updateRuntimeConfiguration(CHAIN_ID, configuration);

        verify(consulClient).createOrUpdateKV(SETTINGS_KEY + "/" + CHAIN_ID, configuration);
    }

    @Test
    void deletesTheOverrideWhenTheChainInheritsEverySetting() {
        when(chainFinderService.findById(CHAIN_ID)).thenReturn(new Chain());

        service.updateRuntimeConfiguration(CHAIN_ID, new ChainRuntimeConfigurationImpl());

        verify(consulClient).deleteKey(SETTINGS_KEY + "/" + CHAIN_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-json", "null"})
    void omitsMalformedConfigurationsFromBulkReads(String malformed) {
        KeyResponse chain = settings(CHAIN_ID, "{\"sessionsLoggingLevel\":\"DEBUG\"}");
        KeyResponse sibling = settings("sibling", "{\"sessionsLoggingLevel\":\"INFO\"}");
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(chain, sibling)));
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 10, "20s"))
            .thenReturn(Pair.of(11L, List.of(settings(CHAIN_ID, malformed), sibling)));

        service.updateRuntimeConfigurationCache();
        assertEquals(Set.of(CHAIN_ID, "sibling"), service.getCachedConfigurations().keySet());

        service.updateRuntimeConfigurationCache();

        assertEquals(Set.of("sibling"), service.getCachedConfigurations().keySet());
        assertTrue(service.getRuntimeConfiguration(CHAIN_ID).isEmpty());
    }

    private static KeyResponse settings(String key, String json) {
        return KeyResponse.builder()
            .key(SETTINGS_KEY + "/" + key)
            .value(Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)))
            .build();
    }
}
