package org.qubership.integration.platform.engine.service.runtimecfg;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;
import org.qubership.integration.platform.engine.configuration.consul.ConsulKeysProperties;
import org.qubership.integration.platform.engine.consul.ConsulClient;
import org.qubership.integration.platform.engine.consul.KVNotFoundException;
import org.qubership.integration.platform.engine.model.consul.KeyResponse;
import org.qubership.integration.platform.engine.model.logging.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

@Slf4j
@Service
public class ChainRuntimeConfigurationService {
    private static final String WAIT_TIMEOUT_STRING = "20s";
    private static final String DEFAULT_CONSUL_SETTING_KEY = "default-settings";
    private static final ChainRuntimeConfiguration DEFAULT_CHAIN_RUNTIME_CONFIGURATION =
        ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.OFF)
            .logLoggingLevel(LogLoggingLevel.ERROR)
            .logPayload(Set.of(LogPayload.HEADERS, LogPayload.PROPERTIES))
            .dptEventsEnabled(false)
            .maskingEnabled(true)
            .sessionLogDetails(SessionLogDetails.OFF)
            .maskedFields(Collections.emptySet())
            .build();

    private record VersionedValue<T>(T value, long version) {}

    private VersionedValue<Map<String, VersionedValue<ChainRuntimeConfiguration>>> cache
        = new VersionedValue<>(Collections.emptyMap(), 0L);

    private final ConsulClient consulClient;
    private final ObjectMapper objectMapper;
    private final ConsulKeysProperties consulKeysProperties;
    private final ChainRuntimeConfigurationCombiner chainRuntimeConfigurationCombiner;

    @Autowired
    public ChainRuntimeConfigurationService(
        ConsulClient consulClient,
        @Qualifier("jsonMapper") ObjectMapper objectMapper,
        ConsulKeysProperties consulKeysProperties,
        ChainRuntimeConfigurationCombiner chainRuntimeConfigurationCombiner
    ) {
        this.consulClient = consulClient;
        this.objectMapper = objectMapper;
        this.consulKeysProperties = consulKeysProperties;
        this.chainRuntimeConfigurationCombiner = chainRuntimeConfigurationCombiner;
    }

    public ChainRuntimeConfiguration getEffectiveRuntimeConfiguration(String chainId) {
        return chainRuntimeConfigurationCombiner.merge(
            ChainRuntimeConfiguration.builder()
                .logLoggingLevel(LogLoggingLevel.defaultLevel())
                .build(),
            DEFAULT_CHAIN_RUNTIME_CONFIGURATION,
            getFromCache(DEFAULT_CONSUL_SETTING_KEY),
            getFromCache(chainId)
        );
    }

    public void updateRuntimeConfigurationCache() {
        Pair<Long, List<KeyResponse>> response = Pair.of(0L, Collections.emptyList());
        try {
            response = consulClient.waitForKVChanges(buildRuntimeConfigKeyPrefix(),
                false, cache.version(), WAIT_TIMEOUT_STRING);
        } catch (KVNotFoundException e) {
            // do nothing
        }
        long version = response.getLeft();
        boolean hasChanges = version != cache.version();
        if (!hasChanges) {
            return;
        }
        cache = new VersionedValue<>(
            response.getRight().stream()
                .map(this::processKeyResponse)
                .filter(p -> nonNull(p.getKey()) && nonNull(p.getValue()))
                .collect(Collectors.toMap(Pair::getKey, Pair::getValue)),
            version
        );
    }

    private Pair<String, VersionedValue<ChainRuntimeConfiguration>> processKeyResponse(KeyResponse keyResponse) {
        String chainId = parseChainId(keyResponse);
        if (isNull(chainId)) {
            log.debug("Skip unknown KV (key={}) during parse chains runtime config: ", keyResponse.getKey());
            return Pair.of(null, null);
        }
        String value = keyResponse.getDecodedValue();
        try {
            ChainRuntimeConfiguration chainRuntimeConfiguration = objectMapper.readValue(value, ChainRuntimeConfiguration.class);
            return Pair.of(chainId, new VersionedValue<>(chainRuntimeConfiguration, keyResponse.getModifyIndex()));
        } catch (Exception e) {
            log.warn("Failed to deserialize runtime properties update for chain: {}, error: {}", chainId, e.getMessage());
            return Pair.of(chainId, new VersionedValue<>(
                Optional.ofNullable(cache.value().get(chainId))
                    .map(VersionedValue::value)
                    .orElseGet(ChainRuntimeConfiguration::new),
                keyResponse.getModifyIndex()));
        }
    }

    private @Nullable String parseChainId(KeyResponse k) {
        String[] keys = k.getKey().split("/");
        int keyIndex = getKeyIndex(keys, consulKeysProperties.getRuntimeConfigurations());
        int chainIdTargetIndex = keyIndex + 2;
        boolean keyIsValid = keyIndex != -1 && keys.length > chainIdTargetIndex && StringUtils.isNotEmpty(keys[chainIdTargetIndex]);
        return keyIsValid ? keys[chainIdTargetIndex] : null;
    }

    private int getKeyIndex(String[] keys, String targetKey) {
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

    private String buildRuntimeConfigKeyPrefix() {
        return consulKeysProperties.getPrefix()
            + consulKeysProperties.getEngineConfigRoot()
            + consulKeysProperties.getRuntimeConfigurations()
            + consulKeysProperties.getChains();
    }

    private ChainRuntimeConfiguration getFromCache(String chainId) {
        return Optional.ofNullable(cache.value().get(chainId)).map(VersionedValue::value).orElse(null);
    }
}
