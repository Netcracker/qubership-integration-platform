package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kubernetes.client.openapi.models.V1ObjectMetaBuilder;
import io.kubernetes.client.util.Yaml;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.ConsulKV;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class ChainRuntimeConfigurationResourceBuilder {
    private final ObjectMapper objectMapper;
    private final ConsulKeysProperties consulKeysProperties;

    @Autowired
    public ChainRuntimeConfigurationResourceBuilder(
        @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
        ConsulKeysProperties consulKeysProperties
    ) {
        this.objectMapper = objectMapper;
        this.consulKeysProperties = consulKeysProperties;
    }

    public String build(String resourceName, Map<String, ChainRuntimeConfiguration> chainRuntimeConfigurations) {
        ConsulKV consulKV = ConsulKV.builder()
            .apiVersion(ConsulKV.API_GROUP + "/" + ConsulKV.API_VERSION)
            .kind(ConsulKV.RESOURCE_KIND)
            .metadata(new V1ObjectMetaBuilder()
                .withName(resourceName)
                .build()
            )
            .spec(ConsulKV.ConsulKVSpec.builder()
                .kv(chainRuntimeConfigurations.entrySet().stream()
                    .map(entry -> ConsulKV.ConsulKVItem.builder()
                        .key(buildChainRuntimeConfigKey(entry.getKey()))
                        .value(serializeChainRuntimeConfiguration(entry.getKey(), entry.getValue()))
                        .build())
                    .toList())
                .build())
            .build();

        // 2. Serialize to YAML String
        return Yaml.dump(consulKV);
    }

    private String serializeChainRuntimeConfiguration(
        String chainId,
        ChainRuntimeConfiguration chainRuntimeConfiguration
    ) {
        try {
            return objectMapper.writeValueAsString(chainRuntimeConfiguration);
        } catch (JsonProcessingException e) {
            String message = "Failed to serialize runtime configuration for chain " + chainId + ": " + e.getMessage();
            throw new RuntimeException(message, e);
        }
    }

    private String buildRuntimeConfigKeyPrefix() {
        return consulKeysProperties.getPrefixTemplate()
            + consulKeysProperties.getEngineConfigRoot()
            + consulKeysProperties.getRuntimeConfigurations()
            + consulKeysProperties.getChains();
    }

    private String buildChainRuntimeConfigKey(String chainId) {
        return removeLeadingSlash(buildRuntimeConfigKeyPrefix()) + "/" + chainId;
    }

    private String removeLeadingSlash(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
