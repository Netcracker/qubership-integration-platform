package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChainRuntimeConfigurationReaderTest {
    private static final String PREFIX = "/config/test/cip-engine-configurations/runtime-configurations/chains";

    @Mock
    private ConsulClient consulClient;
    @Mock
    private ChainFinderService chainFinderService;
    @Mock
    private ActionsLogService actionLogger;

    private ChainRuntimeConfigurationService service;

    @BeforeEach
    void setUp() {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/test");
        keys.setEngineConfigRoot("/cip-engine-configurations");
        keys.setRuntimeConfigurations("/runtime-configurations");
        keys.setChains("/chains");
        service = new ChainRuntimeConfigurationService(chainFinderService, consulClient,
                new MapperAutoConfiguration().primaryObjectMapper(), actionLogger, keys);
    }

    @Test
    void readsMaskedFieldNamesFromConsul() {
        KeyResponse entry = key("chain", "{\"maskedFields\":[{\"name\":\"password\"}]}", 7);
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "0")).thenReturn(Pair.of(10L, List.of(entry)));

        var configuration = service.readRuntimeConfigurations().value().get("chain").value();

        assertThat(configuration.getMaskedFields()).extracting(field -> field.getName()).containsExactly("password");
    }

    @Test
    void cacheRefreshParsesOnlyWhenTheVersionChanges() {
        KeyResponse previous = key("chain", "{\"sessionsLoggingLevel\":\"INFO\"}", 7);
        KeyResponse unchanged = mock(KeyResponse.class);
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "20s")).thenReturn(Pair.of(10L, List.of(previous)));
        when(consulClient.waitForKVChanges(PREFIX, false, 10, "20s")).thenReturn(Pair.of(10L, List.of(unchanged)));
        service.updateRuntimeConfigurationCache();

        service.updateRuntimeConfigurationCache();

        assertThat(service.getCachedConfigurations().get("chain").getSessionsLoggingLevel()).isEqualTo(SessionsLoggingLevel.INFO);
        verifyNoInteractions(unchanged);
    }

    @Test
    void freshReadReturnsNewVersionsWithoutUpdatingCache() {
        KeyResponse previous = key("chain", "{\"sessionsLoggingLevel\":\"INFO\"}", 7);
        KeyResponse current = key("chain", "{\"sessionsLoggingLevel\":\"DEBUG\"}", 11);
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "20s")).thenReturn(Pair.of(10L, List.of(previous)));
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "0")).thenReturn(Pair.of(11L, List.of(current)));
        when(consulClient.waitForKVChanges(PREFIX, false, 10, "20s")).thenReturn(Pair.of(11L, List.of(current)));
        service.updateRuntimeConfigurationCache();

        var result = service.readRuntimeConfigurations();

        assertThat(result.version()).isEqualTo(11);
        assertThat(result.value().get("chain").version()).isEqualTo(11);
        assertThat(result.value().get("chain").value().getSessionsLoggingLevel()).isEqualTo(SessionsLoggingLevel.DEBUG);
        assertThat(service.getCachedConfigurations().get("chain").getSessionsLoggingLevel()).isEqualTo(SessionsLoggingLevel.INFO);
        service.updateRuntimeConfigurationCache();
        assertThat(service.getCachedConfigurations().get("chain").getSessionsLoggingLevel()).isEqualTo(SessionsLoggingLevel.DEBUG);
        verifyNoInteractions(chainFinderService, actionLogger);
    }

    @Test
    void freshReadDistinguishesMalformedValuesFromMissingKeys() {
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "0"))
                .thenReturn(Pair.of(12L, List.of(key("chain", "invalid", 7))))
                .thenThrow(new KVNotFoundException("Prefix is absent"));

        var malformed = service.readRuntimeConfigurations().value().get("chain");

        assertThat(malformed.version()).isEqualTo(7);
        assertThat(malformed.value()).isNull();
        assertThat(service.readRuntimeConfigurations().value()).isEmpty();
    }

    @Test
    void ignoresUnrecognizedKeysAndKeepsValidChainSettingsInTheSameResponse() {
        KeyResponse unknownPrefix = key("other", "{}", 1);
        unknownPrefix.setKey("config/test/other/chains/other");
        KeyResponse missingChainId = key("", "{}", 2);
        KeyResponse emptyChainId = key("/nested", "{}", 3);
        KeyResponse valid = key("chain", "{\"maskingEnabled\":true}", 4);
        when(consulClient.waitForKVChanges(PREFIX, false, 0, "0"))
            .thenReturn(Pair.of(10L, List.of(unknownPrefix, missingChainId, emptyChainId, valid)));

        var configurations = service.readRuntimeConfigurations().value();

        assertThat(configurations).containsOnlyKeys("chain");
        assertThat(configurations.get("chain").value().getMaskingEnabled()).isTrue();
    }

    private static KeyResponse key(String chainId, String json, long modifyIndex) {
        return KeyResponse.builder()
                .key(PREFIX.substring(1) + "/" + chainId)
                .value(Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)))
                .modifyIndex(modifyIndex)
                .build();
    }
}
