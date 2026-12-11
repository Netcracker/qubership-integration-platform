package org.qubership.integration.platform.engine.consul.updates.parsers;

import io.vertx.ext.consul.KeyValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.MaskedField;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimeConfigurationCombiner;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimePropertiesService;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;
import org.qubership.integration.platform.engine.testutils.ObjectMappers;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class ChainRuntimePropertiesUpdateParserTest {

    private static final String PREFIX = "root/runtime-configurations/chains/";

    private final ChainRuntimePropertiesUpdateParser parser = new ChainRuntimePropertiesUpdateParser();

    @BeforeEach
    void setUp() {
        parser.keyRuntimeConfigurations = "/runtime-configurations";
        parser.objectMapper = ObjectMappers.getObjectMapper();
    }

    @Test
    void shouldReturnRuntimePropertiesMappedByChainIdWhenEntriesValid() {
        Map<String, ChainRuntimeConfiguration> result = parser.apply(List.of(
                entry(PREFIX + "first", "{\"maskingEnabled\":true}"),
                entry(PREFIX + "second", "{\"dptEventsEnabled\":true}")
        ));

        assertEquals(2, result.size());
        assertTrue(result.get("first").isMaskingEnabled());
        assertTrue(result.get("second").isDptEventsEnabled());
    }

    @Test
    void shouldSkipEntriesWhenKeysAreInvalid() {
        assertTrue(parser.apply(List.of(entry("root/other-config/chains/chain", "{}"))).isEmpty());
    }

    @Test
    void shouldReturnNullValueWhenEntryCannotBeDeserialized() {
        Map<String, ChainRuntimeConfiguration> result =
                parser.apply(List.of(entry(PREFIX + "malformed", "invalid-json")));

        assertTrue(result.containsKey("malformed"));
        assertNull(result.get("malformed"));
    }

    @Test
    void shouldInheritDefaultMaskedFieldsUnlessTheChainSuppliesItsOwnList() {
        ChainRuntimePropertiesService service = new ChainRuntimePropertiesService(new ChainRuntimeConfigurationCombiner());
        service.updateRuntimeProperties(parser.apply(List.of(
                entry(PREFIX + "default-settings", "{\"maskedFields\":[{\"name\":\"customerToken\"}]}"),
                entry(PREFIX + "inherited", "{\"maskingEnabled\":true}"),
                entry(PREFIX + "cleared", "{\"maskedFields\":[]}"),
                entry(PREFIX + "replaced", "{\"maskedFields\":[{\"name\":\"accountNumber\"}]}")
        )));

        assertEquals(List.of(new MaskedField("customerToken")),
                List.copyOf(service.getActualProperties("inherited").getMaskedFields()));
        assertTrue(service.getActualProperties("cleared").getMaskedFields().isEmpty());
        assertEquals(List.of(new MaskedField("accountNumber")),
                List.copyOf(service.getActualProperties("replaced").getMaskedFields()));
    }

    @Test
    void shouldUseDefaultsWhenAnEntryCannotBeDeserialized() {
        ChainRuntimePropertiesService service = new ChainRuntimePropertiesService(new ChainRuntimeConfigurationCombiner());
        service.updateRuntimeProperties(parser.apply(List.of(
                entry(PREFIX + "malformed", "{\"maskedFields\":[{\"name\":\"customerToken\"}]}"),
                entry(PREFIX + "updated", "{\"sessionsLoggingLevel\":\"DEBUG\"}"),
                entry(PREFIX + "removed", "{\"sessionsLoggingLevel\":\"DEBUG\"}")
        )));

        service.updateRuntimeProperties(parser.apply(List.of(
                entry(PREFIX + "default-settings", "{\"sessionsLoggingLevel\":\"ERROR\"}"),
                entry(PREFIX + "malformed", "invalid-json"),
                entry(PREFIX + "updated", "{\"sessionsLoggingLevel\":\"INFO\"}"),
                entry(PREFIX + "new-malformed", "invalid-json")
        )));

        assertTrue(service.getActualProperties("malformed").getMaskedFields().isEmpty());
        assertEquals(SessionsLoggingLevel.ERROR, service.getActualProperties("malformed").getSessionsLoggingLevel());
        assertEquals(SessionsLoggingLevel.INFO, service.getActualProperties("updated").getSessionsLoggingLevel());
        assertEquals(SessionsLoggingLevel.ERROR, service.getActualProperties("removed").getSessionsLoggingLevel());
        assertEquals(
                SessionsLoggingLevel.ERROR, service.getActualProperties("new-malformed").getSessionsLoggingLevel());
    }

    @Test
    void shouldReturnEmptyMapWhenEntriesEmpty() {
        assertTrue(parser.apply(List.of()).isEmpty());
    }

    private static KeyValue entry(String key, String value) {
        return new KeyValue()
                .setKey(key)
                .setValue(value);
    }
}
