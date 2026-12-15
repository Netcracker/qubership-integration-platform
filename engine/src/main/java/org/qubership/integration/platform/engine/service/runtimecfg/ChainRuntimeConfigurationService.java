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
import java.util.concurrent.atomic.AtomicReference;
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

    private final AtomicReference<VersionedValue<Map<String, VersionedValue<ChainRuntimeConfiguration>>>> cache
        = new AtomicReference<>(new VersionedValue<>(Collections.emptyMap(), 0L));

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
        var configurations = cache.get().value();
        return chainRuntimeConfigurationCombiner.merge(
            ChainRuntimeConfiguration.builder()
                .logLoggingLevel(LogLoggingLevel.defaultLevel())
                .build(),
            DEFAULT_CHAIN_RUNTIME_CONFIGURATION,
            getFromCache(configurations, DEFAULT_CONSUL_SETTING_KEY),
            getFromCache(configurations, chainId)
        );
    }

    public void refreshForDeployment() {
        try {
            refreshCache(false);
        } catch (Exception e) {
            log.warn("Failed to refresh runtime configuration from Consul before deployment. Using cached settings.", e);
        }
    }

    public void updateRuntimeConfigurationCache() {
        refreshCache(true);
    }

    private void refreshCache(boolean waitForChanges) {
        var previous = cache.get();
        Pair<Long, List<KeyResponse>> response;
        try {
            response = consulClient.waitForKVChanges(buildRuntimeConfigKeyPrefix(), false,
                waitForChanges ? previous.version() : 0L, WAIT_TIMEOUT_STRING);
        } catch (KVNotFoundException e) {
            response = Pair.of(0L, Collections.emptyList());
        }
        long version = response.getLeft();
        if (waitForChanges && version == previous.version()) {
            return;
        }
        var configurations = response.getRight().stream()
            .map(this::processKeyResponse)
            .filter(p -> nonNull(p.getKey()) && nonNull(p.getValue()))
            .collect(Collectors.toMap(Pair::getKey, Pair::getValue));
        var updated = new VersionedValue<>(configurations, version);
        if (waitForChanges) {
            cache.compareAndSet(previous, updated);
        } else {
            // Consul can reset its index, so compare versions only when another refresh published first.
            cache.updateAndGet(current -> current == previous || version > current.version() ? updated : current);
        }
    }

    private Pair<String, VersionedValue<ChainRuntimeConfiguration>> processKeyResponse(KeyResponse keyResponse) {
        String chainId = parseChainId(keyResponse);
        if (isNull(chainId)) {
            log.error("Skipping Consul key {} because the engine could not extract a chain ID", keyResponse.getKey());
            return Pair.of(null, null);
        }
        String value = keyResponse.getDecodedValue();
        try {
            ChainRuntimeConfiguration chainRuntimeConfiguration = objectMapper.readValue(value, ChainRuntimeConfiguration.class);
            return Pair.of(chainId, new VersionedValue<>(chainRuntimeConfiguration, keyResponse.getModifyIndex()));
        } catch (Exception e) {
            log.error("Failed to deserialize runtime properties update for chain: {}, error: {}", chainId, e.getMessage());
            return Pair.of(chainId, new VersionedValue<>(null, keyResponse.getModifyIndex()));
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

    private ChainRuntimeConfiguration getFromCache(Map<String, VersionedValue<ChainRuntimeConfiguration>> configurations,
                                                   String chainId) {
        return Optional.ofNullable(configurations.get(chainId)).map(VersionedValue::value).orElse(null);
    }
}
