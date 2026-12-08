package org.qubership.integration.platform.runtime.catalog.service.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.Environment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.system.IntegrationSystem;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceEnvironmentMapperTest {

    private final ServiceEnvironmentMapper mapper = mapper();

    @Test
    void mapsMissingPropertiesToMutableEmptyMap() {
        ServiceEnvironment environment = mapper.toServiceEnvironment(environmentWith(null));

        assertThat(environment.getProperties()).isEmpty();
        environment.getProperties().put("key", "value");
        assertThat(environment.getProperties()).containsEntry("key", "value");
    }

    @Test
    void mapsNullNodePropertiesToMutableEmptyMap() {
        ServiceEnvironment environment = mapper.toServiceEnvironment(environmentWith(NullNode.getInstance()));

        assertThat(environment.getProperties()).isEmpty();
        environment.getProperties().put("key", "value");
        assertThat(environment.getProperties()).containsEntry("key", "value");
    }

    @Test
    void mapsPresentProperties() {
        ServiceEnvironment environment = mapper.toServiceEnvironment(
                environmentWith(new ObjectMapper().valueToTree(Map.of("key", "value"))));

        assertThat(environment.getProperties()).containsEntry("key", "value");
    }

    private static ServiceEnvironmentMapper mapper() {
        ServiceEnvironmentMapperImpl mapper = new ServiceEnvironmentMapperImpl();
        mapper.objectMapper = new ObjectMapper();
        return mapper;
    }

    private static Environment environmentWith(JsonNode properties) {
        return Environment.builder()
                .id("env-1")
                .address("http://example.com")
                .properties(properties)
                .system(IntegrationSystem.builder().id("sys-1").build())
                .build();
    }
}
