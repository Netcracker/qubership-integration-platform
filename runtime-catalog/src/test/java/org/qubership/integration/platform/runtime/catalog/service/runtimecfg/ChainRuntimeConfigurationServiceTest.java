package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.LogLoggingLevel;
import org.qubership.integration.platform.chain.model.runtimecfg.LogPayload;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionLogDetails;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.model.deployment.properties.DeploymentRuntimeProperties;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.runtime.catalog.testutils.TestUtils.YAML_MAPPER;

@ExtendWith(MockitoExtension.class)
class ChainRuntimeConfigurationServiceTest {
    private static final String SETTINGS_KEY = "/config/test/cip-engine-configurations/runtime-configurations/chains";
    private static final String LOOKUP_ID = "lookup-id";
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
        keys.setPrefixTemplate("/config/{{ .Values.NAMESPACE }}");
        keys.setEngineConfigRoot("/cip-engine-configurations");
        keys.setRuntimeConfigurations("/runtime-configurations");
        keys.setChains("/chains");
        service = new ChainRuntimeConfigurationService(chainFinderService, consulClient, objectMapper, actionLogger,
            keys, new ChainRuntimeConfigurationResourceBuilder(objectMapper, keys));
    }

    @Test
    void exportsNoConsulKeysBeforeTheFirstCacheUpdate() throws Exception {
        JsonNode resource = YAML_MAPPER.readTree(service.exportAsCustomResource("empty-logs"));

        assertEquals("empty-logs", resource.at("/metadata/name").textValue());
        assertEquals(List.of(), resource.findValues("key"));
    }

    @Test
    void exportsEachCachedConfigurationWithoutItsConsulVersion() throws Exception {
        String orders = "{\"sessionsLoggingLevel\":\"DEBUG\"}";
        String payments = "{\"maskingEnabled\":false}";
        KeyResponse first = settings("orders", orders);
        first.setModifyIndex(7L);
        KeyResponse second = settings("payments", payments);
        second.setModifyIndex(9L);
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(first, second)));
        service.updateRuntimeConfigurationCache();

        JsonNode resource = YAML_MAPPER.readTree(service.exportAsCustomResource("chain-logs"));

        assertEquals("chain-logs", resource.at("/metadata/name").textValue());
        Map<String, JsonNode> exported = new HashMap<>();
        for (JsonNode entry : resource.at("/spec/kv")) {
            exported.put(entry.path("key").textValue(), objectMapper.readTree(entry.path("value").textValue()));
        }
        String prefix = "/config/{{ .Values.NAMESPACE }}/cip-engine-configurations/runtime-configurations/chains/";
        assertEquals(Map.of(prefix + "orders", objectMapper.readTree(orders),
            prefix + "payments", objectMapper.readTree(payments)), exported);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-json", "null"})
    void omitsMalformedConfigurationsFromTheExport(String malformed) throws Exception {
        KeyResponse chain = settings(CHAIN_ID, malformed);
        KeyResponse sibling = settings("sibling", "{\"sessionsLoggingLevel\":\"INFO\"}");
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(chain, sibling)));

        service.updateRuntimeConfigurationCache();

        JsonNode resource = YAML_MAPPER.readTree(service.exportAsCustomResource("chain-logs"));

        String prefix = "/config/{{ .Values.NAMESPACE }}/cip-engine-configurations/runtime-configurations/chains/";
        List<String> exportedKeys = resource.findValues("key").stream().map(JsonNode::textValue).toList();

        assertEquals(List.of(prefix + "sibling"), exportedKeys);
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
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));
        var configuration = ChainRuntimeConfigurationImpl.builder().maskedFields(List.of()).build();

        service.updateRuntimeConfiguration(LOOKUP_ID, configuration);

        verify(consulClient).createOrUpdateKV(SETTINGS_KEY + "/" + CHAIN_ID, configuration);
    }

    @Test
    void deletesTheOverrideWhenTheChainInheritsEverySetting() {
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));

        service.updateRuntimeConfiguration(LOOKUP_ID, new ChainRuntimeConfigurationImpl());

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

    @Test
    void returnsFallbackConsulAndChainSettingsAsSeparateLayers() {
        var fallback = service.getRuntimeConfigurations(CHAIN_ID);
        assertEquals(SessionsLoggingLevel.OFF, fallback.getFallbackDefault().getSessionsLoggingLevel());
        assertNull(fallback.getConsulDefault());
        assertNull(fallback.getCustom());

        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s")).thenReturn(Pair.of(10L, List.of(
            settings("default-settings", "{\"sessionsLoggingLevel\":\"INFO\"}"),
            settings(CHAIN_ID, "{\"maskingEnabled\":false}"))));
        service.updateRuntimeConfigurationCache();

        var layers = service.getRuntimeConfigurations(CHAIN_ID);
        assertEquals(fallback.getFallbackDefault(), layers.getFallbackDefault());
        assertEquals(ChainRuntimeConfigurationImpl.builder().sessionsLoggingLevel(SessionsLoggingLevel.INFO).build(),
            layers.getConsulDefault());
        assertEquals(ChainRuntimeConfigurationImpl.builder().maskingEnabled(false).build(), layers.getCustom());
    }

    @Test
    void createsLegacyLoggingSettingsWithVersionZero() {
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));
        when(consulClient.getKV(SETTINGS_KEY + "/" + CHAIN_ID, false))
            .thenThrow(new KVNotFoundException());
        var logging = DeploymentRuntimeProperties.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.DEBUG)
            .logLoggingLevel(LogLoggingLevel.INFO)
            .sessionLogDetails(SessionLogDetails.FULL)
            .logPayload(Set.of(LogPayload.BODY))
            .dptEventsEnabled(true)
            .maskingEnabled(false)
            .build();

        service.updateLoggingSettings(LOOKUP_ID, logging);

        var expected = ChainRuntimeConfigurationImpl.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.DEBUG)
            .logLoggingLevel(LogLoggingLevel.INFO)
            .sessionLogDetails(SessionLogDetails.FULL)
            .logPayload(Set.of(LogPayload.BODY))
            .dptEventsEnabled(true)
            .maskingEnabled(false)
            .build();
        verify(consulClient).checkAndSetKV(SETTINGS_KEY + "/" + CHAIN_ID, expected, 0L);
        verify(actionLogger).logAction(argThat(action -> action.getOperation() == LogOperation.CREATE));
    }

    @Test
    void legacyLoggingUpdatePreservesMaskedFieldsAndUsesTheKeysModifyIndex() {
        consulHasLoggingSettingsWithMaskedField();
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));

        service.updateLoggingSettings(LOOKUP_ID, DeploymentRuntimeProperties.builder().maskingEnabled(true).build());

        var expected = ChainRuntimeConfigurationImpl.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.OFF)
            .logLoggingLevel(LogLoggingLevel.WARN)
            .sessionLogDetails(SessionLogDetails.OFF)
            .dptEventsEnabled(false)
            .maskingEnabled(true)
            .maskedFields(List.of(new MaskedFieldImpl("token")))
            .build();
        verify(consulClient).checkAndSetKV(SETTINGS_KEY + "/" + CHAIN_ID, expected, 7L);
        verify(actionLogger).logAction(argThat(action -> action.getOperation() == LogOperation.UPDATE));
    }

    @Test
    void removingLegacyLoggingSettingsKeepsOnlyTheMaskedFields() {
        consulHasLoggingSettingsWithMaskedField();
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));

        service.removeLoggingSettings(LOOKUP_ID);

        var expected = ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(new MaskedFieldImpl("token"))).build();
        verify(consulClient).checkAndSetKV(SETTINGS_KEY + "/" + CHAIN_ID, expected, 7L);
    }

    @Test
    void createsWhenTheWatchCacheStillHoldsTheDeletedChain() {
        cacheStaleConfiguration(7L);
        when(chainFinderService.findById(LOOKUP_ID)).thenReturn(new Chain(CHAIN_ID));
        when(consulClient.getKV(SETTINGS_KEY + "/" + CHAIN_ID, false))
            .thenThrow(new KVNotFoundException());

        service.updateLoggingSettings(LOOKUP_ID, DeploymentRuntimeProperties.builder().maskingEnabled(true).build());

        verify(consulClient).checkAndSetKV(eq(SETTINGS_KEY + "/" + CHAIN_ID), any(), eq(0L));
        verify(actionLogger).logAction(argThat(action -> action.getOperation() == LogOperation.CREATE));
    }

    private void consulHasLoggingSettingsWithMaskedField() {
        KeyResponse chain = settings(CHAIN_ID, """
            {"sessionsLoggingLevel":"DEBUG","maskingEnabled":false,"maskedFields":[{"name":"token"}]}
            """);
        chain.setModifyIndex(7L);
        when(consulClient.getKV(SETTINGS_KEY + "/" + CHAIN_ID, false)).thenReturn(List.of(chain));
    }

    private void cacheStaleConfiguration(long modifyIndex) {
        KeyResponse chain = settings(CHAIN_ID, "{\"sessionsLoggingLevel\":\"DEBUG\"}");
        chain.setModifyIndex(modifyIndex);
        when(consulClient.waitForKVChanges(SETTINGS_KEY, false, 0, "20s")).thenReturn(Pair.of(10L, List.of(chain)));
        service.updateRuntimeConfigurationCache();
    }
}
