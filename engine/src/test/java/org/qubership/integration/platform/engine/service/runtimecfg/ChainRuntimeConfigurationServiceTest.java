package org.qubership.integration.platform.engine.service.runtimecfg;

import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.configuration.MapperConfiguration;
import org.qubership.integration.platform.engine.configuration.consul.ConsulKeysProperties;
import org.qubership.integration.platform.engine.consul.ConsulClient;
import org.qubership.integration.platform.engine.consul.KVNotFoundException;
import org.qubership.integration.platform.engine.model.consul.KeyResponse;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.LogLoggingLevel;
import org.qubership.integration.platform.engine.model.logging.MaskedField;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChainRuntimeConfigurationServiceTest {
    private static final String SETTINGS_KEY = "/config/test/cip-engine-configurations/runtime-configurations/chains";
    private static final String CHAIN_ID = "chain";

    private final ConsulClient client = mock(ConsulClient.class);
    private ChainRuntimeConfigurationService service;

    @BeforeEach
    void setUp() {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/test");
        keys.setEngineConfigRoot("/cip-engine-configurations");
        keys.setRuntimeConfigurations("/runtime-configurations");
        keys.setChains("/chains");
        service = new ChainRuntimeConfigurationService(client, new MapperConfiguration().objectMapper(),
            keys, new ChainRuntimeConfigurationCombiner());
    }

    @Test
    void combinesConsulDefaultsAndChainSettings() {
        KeyResponse defaults = settings("default-settings", """
            {"sessionsLoggingLevel":"INFO","logLoggingLevel":"WARN"}
            """);
        KeyResponse chain = settings(CHAIN_ID, """
            {"sessionsLoggingLevel":"DEBUG","maskedFields":[{"name":"customerToken"}]}
            """);
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(defaults, chain)));

        service.updateRuntimeConfigurationCache();

        ChainRuntimeConfiguration effective = service.getEffectiveRuntimeConfiguration(CHAIN_ID);
        assertEquals(SessionsLoggingLevel.DEBUG, effective.getSessionsLoggingLevel());
        assertEquals(LogLoggingLevel.WARN, effective.getLogLoggingLevel());
        assertEquals(List.of(new MaskedField("customerToken")), List.copyOf(effective.getMaskedFields()));
        assertEquals(SessionsLoggingLevel.INFO, service.getEffectiveRuntimeConfiguration("another-chain").getSessionsLoggingLevel());
    }

    @Test
    void inheritsDefaultMaskedFieldsUnlessTheChainSuppliesItsOwnList() {
        KeyResponse defaults = settings("default-settings", """
            {"maskedFields":[{"name":"customerToken"}]}
            """);
        KeyResponse chain = settings(CHAIN_ID, "{\"maskingEnabled\":true}");
        KeyResponse cleared = settings("cleared", "{\"maskedFields\":[]}");
        KeyResponse replaced = settings("replaced", "{\"maskedFields\":[{\"name\":\"accountNumber\"}]}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(defaults, chain, cleared, replaced)));

        service.updateRuntimeConfigurationCache();

        assertEquals(List.of(new MaskedField("customerToken")),
            List.copyOf(service.getEffectiveRuntimeConfiguration(CHAIN_ID).getMaskedFields()));
        assertTrue(service.getEffectiveRuntimeConfiguration("cleared").getMaskedFields().isEmpty());
        assertEquals(List.of(new MaskedField("accountNumber")),
            List.copyOf(service.getEffectiveRuntimeConfiguration("replaced").getMaskedFields()));
    }

    @Test
    void fallsBackToConsulDefaultsWhenChainSettingsBecomeMalformed() {
        KeyResponse defaults = settings("default-settings", "{\"sessionsLoggingLevel\":\"INFO\"}");
        KeyResponse chain = settings(CHAIN_ID, """
            {"sessionsLoggingLevel":"DEBUG","maskedFields":[{"name":"customerToken"}]}
            """);
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(defaults, chain)));
        when(client.waitForKVChanges(SETTINGS_KEY, false, 10, "20s"))
            .thenReturn(Pair.of(11L, List.of(defaults, settings(CHAIN_ID, "invalid-json"))));

        service.updateRuntimeConfigurationCache();
        assertEquals(SessionsLoggingLevel.DEBUG, service.getEffectiveRuntimeConfiguration(CHAIN_ID).getSessionsLoggingLevel());

        service.updateRuntimeConfigurationCache();

        ChainRuntimeConfiguration effective = service.getEffectiveRuntimeConfiguration(CHAIN_ID);
        assertEquals(SessionsLoggingLevel.INFO, effective.getSessionsLoggingLevel());
        assertTrue(effective.getMaskedFields().isEmpty());
    }

    @Test
    void fallsBackToBuiltInSettingsWhenConsulDeletesTheLastConfiguration() {
        KeyResponse chain = settings(CHAIN_ID, "{\"sessionsLoggingLevel\":\"DEBUG\"}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(chain)));
        when(client.waitForKVChanges(SETTINGS_KEY, false, 10, "20s"))
            .thenThrow(new KVNotFoundException());

        service.updateRuntimeConfigurationCache();
        assertEquals(SessionsLoggingLevel.DEBUG, service.getEffectiveRuntimeConfiguration(CHAIN_ID).getSessionsLoggingLevel());

        service.updateRuntimeConfigurationCache();

        ChainRuntimeConfiguration effective = service.getEffectiveRuntimeConfiguration(CHAIN_ID);
        assertEquals(SessionsLoggingLevel.OFF, effective.getSessionsLoggingLevel());
        assertEquals(LogLoggingLevel.ERROR, effective.getLogLoggingLevel());
        assertTrue(effective.getMaskedFields().isEmpty());
    }

    @Test
    void discardsWatchSnapshotWhenDeploymentRefreshedTheCache() {
        KeyResponse chain = settings(CHAIN_ID, "{\"maskedFields\":[{\"name\":\"customerToken\"}]}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenAnswer(invocation -> {
                service.refreshForDeployment();
                return Pair.of(9L, List.of());
            })
            .thenReturn(Pair.of(10L, List.of(chain)));
        when(client.waitForKVChanges(SETTINGS_KEY, false, 10, "20s"))
            .thenReturn(Pair.of(11L, List.of()));

        service.updateRuntimeConfigurationCache();

        assertEquals(List.of(new MaskedField("customerToken")),
            List.copyOf(service.getEffectiveRuntimeConfiguration(CHAIN_ID).getMaskedFields()));

        service.updateRuntimeConfigurationCache();

        assertTrue(service.getEffectiveRuntimeConfiguration(CHAIN_ID).getMaskedFields().isEmpty());
    }

    @Test
    void appliesNewerDeploymentSettingsWhenTheWatchFinishesFirst() {
        KeyResponse chain = settings(CHAIN_ID, "{\"maskedFields\":[{\"name\":\"customerToken\"}]}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(8L, List.of()))
            .thenAnswer(invocation -> {
                service.updateRuntimeConfigurationCache();
                return Pair.of(10L, List.of(chain));
            });
        when(client.waitForKVChanges(SETTINGS_KEY, false, 8, "20s"))
            .thenReturn(Pair.of(9L, List.of()));
        service.updateRuntimeConfigurationCache();

        service.refreshForDeployment();

        assertEquals(List.of(new MaskedField("customerToken")),
            List.copyOf(service.getEffectiveRuntimeConfiguration(CHAIN_ID).getMaskedFields()));
    }

    @Test
    void keepsNewerSettingsWhenAnEarlierDeploymentReadFinishesLast() {
        KeyResponse chain = settings(CHAIN_ID, "{\"maskedFields\":[{\"name\":\"customerToken\"}]}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenAnswer(invocation -> {
                service.refreshForDeployment();
                return Pair.of(9L, List.of());
            })
            .thenReturn(Pair.of(10L, List.of(chain)));

        service.refreshForDeployment();

        assertEquals(List.of(new MaskedField("customerToken")),
            List.copyOf(service.getEffectiveRuntimeConfiguration(CHAIN_ID).getMaskedFields()));
    }

    @Test
    void keepsCachedSettingsWhenDeploymentRefreshFails() {
        KeyResponse chain = settings(CHAIN_ID, "{\"sessionsLoggingLevel\":\"DEBUG\"}");
        when(client.waitForKVChanges(SETTINGS_KEY, false, 0, "20s"))
            .thenReturn(Pair.of(10L, List.of(chain)))
            .thenThrow(new IllegalStateException("Consul unavailable"));
        service.updateRuntimeConfigurationCache();

        service.refreshForDeployment();

        assertEquals(SessionsLoggingLevel.DEBUG, service.getEffectiveRuntimeConfiguration(CHAIN_ID).getSessionsLoggingLevel());
    }

    private static KeyResponse settings(String key, String json) {
        return KeyResponse.builder()
            .key(SETTINGS_KEY + "/" + key)
            .value(Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)))
            .build();
    }
}
