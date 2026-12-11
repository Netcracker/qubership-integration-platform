package org.qubership.integration.platform.engine.consul.updates.parsers;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.smallrye.common.annotation.Identifier;
import io.vertx.ext.consul.KeyValue;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

@Slf4j
@ApplicationScoped
public class ChainRuntimePropertiesUpdateParser implements Function<List<KeyValue>, Map<String, ChainRuntimeConfiguration>> {
    @ConfigProperty(name = "consul.keys.runtime-configurations")
    String keyRuntimeConfigurations;

    @Inject
    @Identifier("jsonMapper")
    ObjectMapper objectMapper;

    @Override
    public Map<String, ChainRuntimeConfiguration> apply(List<KeyValue> entries) {
        return entries.stream()
            .map(this::processKeyValue)
            .filter(p -> nonNull(p.getKey()))
            .collect(HashMap::new, (configurations, p) -> configurations.put(p.getKey(), p.getValue()), Map::putAll);
    }

    private Pair<String, ChainRuntimeConfiguration> processKeyValue(KeyValue kv) {
        String chainId = parseChainId(kv.getKey());
        if (isNull(chainId)) {
            log.error("Skip unknown KV (key={}) during parse chains runtime config: ", kv.getKey());
            return Pair.of(null, null);
        }

        try {
            ChainRuntimeConfiguration chainRuntimeConfiguration = objectMapper.readValue(
                kv.getValue(), ChainRuntimeConfiguration.class);
            return Pair.of(chainId, chainRuntimeConfiguration);
        } catch (Exception e) {
            log.error("Failed to deserialize runtime properties update for chain: {}, error: {}",
                chainId, e.getMessage());
            return Pair.of(chainId, null);
        }
    }

    private String parseChainId(String k) {
        String[] keys = k.split("/");
        int keyIndex = getKeyIndex(keys, keyRuntimeConfigurations);
        int chainIdTargetIndex = keyIndex + 2;
        boolean keyIsValid = keyIndex != -1
                && keys.length > chainIdTargetIndex
                && StringUtils.isNotEmpty(keys[chainIdTargetIndex]);
        return keyIsValid ? keys[chainIdTargetIndex] : null;
    }

    private static int getKeyIndex(String[] keys, String targetKey) {
        int startIndex = -1;
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            if (("/" + key).equals(targetKey)) {
                startIndex = i;
                break;
            }
        }
        return startIndex;
    }
}
