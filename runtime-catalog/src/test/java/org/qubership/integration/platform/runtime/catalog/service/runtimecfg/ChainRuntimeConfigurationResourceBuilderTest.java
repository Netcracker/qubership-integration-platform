package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.qubership.integration.platform.runtime.catalog.testutils.TestUtils.YAML_MAPPER;

class ChainRuntimeConfigurationResourceBuilderTest {
    private final ObjectMapper objectMapper = new MapperAutoConfiguration().primaryObjectMapper();
    private final ChainRuntimeConfigurationResourceBuilder builder;

    ChainRuntimeConfigurationResourceBuilderTest() {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/dev");
        keys.setPrefixTemplate("/config/{{ .Values.NAMESPACE }}");
        keys.setEngineConfigRoot("/engine");
        keys.setRuntimeConfigurations("/runtime");
        keys.setChains("/chains");
        builder = new ChainRuntimeConfigurationResourceBuilder(objectMapper, keys);
    }

    @Test
    void writesTheConfigurationAsJsonUnderTheTemplatedConsulKey() throws Exception {
        var configuration = ChainRuntimeConfigurationImpl.builder()
            .maskingEnabled(false)
            .maskedFields(List.of(new MaskedFieldImpl("token")))
            .build();

        JsonNode resource = YAML_MAPPER.readTree(builder.build("orders-logs", Map.of("orders", configuration)));

        assertEquals("netcracker.com/v1", resource.path("apiVersion").textValue());
        assertEquals("ConsulKV", resource.path("kind").textValue());
        assertEquals("orders-logs", resource.at("/metadata/name").textValue());
        JsonNode entry = resource.at("/spec/kv/0");
        assertEquals("config/{{ .Values.NAMESPACE }}/engine/runtime/chains/orders", entry.path("key").textValue());
        assertEquals(objectMapper.readTree("""
            {"maskingEnabled":false,"maskedFields":[{"name":"token"}]}
            """), objectMapper.readTree(entry.path("value").textValue()));
    }

    @Test
    void writesTheSameKeysWhenTheTemplateHasNoLeadingSlash() throws Exception {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/dev");
        keys.setPrefixTemplate("config/{{ .Values.NAMESPACE }}");
        keys.setEngineConfigRoot("/engine");
        keys.setRuntimeConfigurations("/runtime");
        keys.setChains("/chains");
        var builderWithoutSlash = new ChainRuntimeConfigurationResourceBuilder(objectMapper, keys);
        var configuration = ChainRuntimeConfigurationImpl.builder().maskingEnabled(false).build();

        JsonNode resource = YAML_MAPPER.readTree(builderWithoutSlash.build("orders-logs", Map.of("orders", configuration)));

        assertEquals("config/{{ .Values.NAMESPACE }}/engine/runtime/chains/orders",
            resource.at("/spec/kv/0/key").textValue());
    }

    @Test
    void preservesTheSerializationFailureWhenAMaskedFieldCannotBeRead() {
        MaskedField unreadable = () -> {
            throw new IllegalStateException("Cannot read the field name");
        };
        var configuration = ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(unreadable)).build();

        Map<String, ChainRuntimeConfiguration> configurations = Map.of("orders", configuration);

        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> builder.build("orders-logs", configurations));

        assertInstanceOf(JsonProcessingException.class, failure.getCause());
        assertTrue(failure.getMessage().contains("orders"),
            "the failure should name the chain it could not serialize: " + failure.getMessage());
    }
}
