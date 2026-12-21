package org.qubership.integration.platform.runtime.catalog.service.runtimecfg;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.jetbrains.annotations.Nullable;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.*;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.events.ChainsDeletedEvent;
import org.qubership.integration.platform.runtime.catalog.model.chain.ChainRuntimeConfigurations;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.model.deployment.properties.DeploymentRuntimeProperties;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.ActionLog;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.EntityType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.actionlog.LogOperation;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.*;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static java.util.Objects.*;

@Slf4j
@Service
public class ChainRuntimeConfigurationService {
    private static final String WAIT_TIMEOUT_STRING = "20s";
    private static final String DEFAULT_CONSUL_SETTING_KEY = "default-settings";
    private static final ChainRuntimeConfiguration DEFAULT_CHAIN_RUNTIME_CONFIGURATION =
        ChainRuntimeConfigurationImpl.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.OFF)
            .logLoggingLevel(LogLoggingLevel.ERROR)
            .logPayload(Set.of(LogPayload.HEADERS, LogPayload.PROPERTIES))
            .dptEventsEnabled(false)
            .maskingEnabled(true)
            .sessionLogDetails(SessionLogDetails.OFF)
            .maskedFields(Collections.emptySet())
            .build();

    public record VersionedValue<T>(T value, long version) {}

    private VersionedValue<Map<String, VersionedValue<ChainRuntimeConfiguration>>> cache
        = new VersionedValue<>(Collections.emptyMap(), 0L);

    private final ChainFinderService chainFinderService;
    private final ConsulClient consulClient;
    private final ObjectReader runtimeConfigurationReader;
    private final ActionsLogService actionLogger;
    private final ConsulKeysProperties consulKeysProperties;
    private final ChainRuntimeConfigurationResourceBuilder chainRuntimeConfigurationResourceBuilder;

    @Autowired
    public ChainRuntimeConfigurationService(
        ChainFinderService chainFinderService,
        ConsulClient consulClient,
        @Qualifier("primaryObjectMapper") ObjectMapper objectMapper,
        ActionsLogService actionLogger,
        ConsulKeysProperties consulKeysProperties,
        ChainRuntimeConfigurationResourceBuilder chainRuntimeConfigurationResourceBuilder
    ) {
        this.chainFinderService = chainFinderService;
        this.consulClient = consulClient;
        // Enum deserializers cache the mapper's case-sensitivity setting.
        ObjectMapper runtimeConfigurationMapper = objectMapper.copy();
        this.runtimeConfigurationReader = runtimeConfigurationMapper.reader()
            .with(runtimeConfigurationMapper.getDeserializationConfig()
                .without(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                .without(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL))
            .forType(ChainRuntimeConfigurationImpl.class);
        this.actionLogger = actionLogger;
        this.consulKeysProperties = consulKeysProperties;
        this.chainRuntimeConfigurationResourceBuilder = chainRuntimeConfigurationResourceBuilder;
    }

    public Optional<ChainRuntimeConfiguration> getRuntimeConfiguration(String chainId) {
        ensureChainExists(chainId);
        return getFromCache(chainId);
    }

    public ChainRuntimeConfigurations getRuntimeConfigurations(String chainId) {
        ensureChainExists(chainId);
        return ChainRuntimeConfigurations.builder()
            .fallbackDefault(DEFAULT_CHAIN_RUNTIME_CONFIGURATION)
            .consulDefault(getFromCache(DEFAULT_CONSUL_SETTING_KEY).orElse(null))
            .custom(getFromCache(chainId).orElse(null))
            .build();
    }

    public void updateRuntimeConfiguration(
        String chainId,
        ChainRuntimeConfiguration chainRuntimeConfiguration
    ) {
        Chain chain = chainFinderService.findById(chainId);
        if (chainRuntimeConfiguration.isEmpty()) {
            deleteRuntimeConfiguration(chain.getId());
            logAction(chain, LogOperation.DELETE);
        } else {
            writeConfiguration(chain.getId(), chainRuntimeConfiguration);
            logAction(chain, LogOperation.CREATE_OR_UPDATE);
        }
    }

    /**
     * @deprecated Use {@link #updateRuntimeConfiguration(String, ChainRuntimeConfiguration)}
     *     with the complete chain configuration, including any masked fields to retain.
     */
    @Deprecated(since = "2027.1")
    public void updateLoggingSettings(
        String chainId,
        DeploymentRuntimeProperties deploymentRuntimeProperties
    ) {
        checkAndSet(
            chainId,
            value -> value.toBuilder()
                .logLoggingLevel(deploymentRuntimeProperties.getLogLoggingLevel())
                .sessionsLoggingLevel(deploymentRuntimeProperties.getSessionsLoggingLevel())
                .logPayload(deploymentRuntimeProperties.getLogPayload())
                .sessionLogDetails(deploymentRuntimeProperties.getSessionLogDetails())
                .dptEventsEnabled(deploymentRuntimeProperties.isDptEventsEnabled())
                .maskingEnabled(deploymentRuntimeProperties.isMaskingEnabled())
                .build()
        );
    }

    /**
     * @deprecated Use {@link #updateRuntimeConfiguration(String, ChainRuntimeConfiguration)}
     *     with a configuration containing only the masked fields to retain.
     */
    @Deprecated(since = "2027.1")
    public void removeLoggingSettings(String chainId) {
        checkAndSet(
            chainId,
            value -> ChainRuntimeConfigurationImpl.builder()
                    .maskedFields(value.getMaskedFields())
                    .build()
        );
    }

    /**
     * @deprecated Use {@link #updateRuntimeConfiguration(String, ChainRuntimeConfiguration)}
     *     to replace the complete configuration.
     */
    @Deprecated(since = "2027.1")
    public void checkAndSet(String chainId, UnaryOperator<ChainRuntimeConfiguration> modifier) {
        Chain chain = chainFinderService.findById(chainId);
        String key = buildChainRuntimeConfigKey(chain.getId());
        // Read the version and value from Consul, not from the watch cache: the cache lags
        // behind writes and deletes, and CAS against a stale version is rejected.
        VersionedValue<ChainRuntimeConfiguration> current = readCurrentConfiguration(key);
        ChainRuntimeConfiguration value = modifier.apply(isNull(current.value())
            ? new ChainRuntimeConfigurationImpl()
            : current.value());
        consulClient.checkAndSetKV(key, value, current.version());
        logAction(chain, current.version() == 0 ? LogOperation.CREATE : LogOperation.UPDATE);
    }

    private VersionedValue<ChainRuntimeConfiguration> readCurrentConfiguration(String key) {
        List<KeyResponse> entries;
        try {
            entries = consulClient.getKV(key, false);
        } catch (KVNotFoundException e) {
            entries = Collections.emptyList();
        }
        if (entries.isEmpty()) {
            return new VersionedValue<>(null, 0L);
        }
        KeyResponse entry = entries.getFirst();
        try {
            ChainRuntimeConfiguration value = runtimeConfigurationReader.readValue(entry.getDecodedValue());
            return new VersionedValue<>(value, entry.getModifyIndex());
        } catch (Exception e) {
            throw new ConsulException("Failed to deserialize chain runtime configuration for key " + key, e);
        }
    }

    public void deleteRuntimeConfiguration(String chainId) {
        consulClient.deleteKey(buildChainRuntimeConfigKey(chainId));
    }

    // Consul is not transactional: a rolled-back deletion must keep the properties of the chains it restores.
    @TransactionalEventListener
    public void onChainsDeleted(ChainsDeletedEvent event) {
        event.chainIds().forEach(this::deleteRuntimeConfiguration);
    }

    public Map<String, ChainRuntimeConfiguration> getCachedConfigurations() {
        return cache.value().entrySet().stream()
            .filter(entry -> nonNull(entry.getValue().value()))
            .collect(Collectors.toMap(
                Map.Entry::getKey,
                entry -> entry.getValue().value())
            );
    }

    public void updateRuntimeConfigurationCache() {
        long currentVersion = cache.version();
        var result = readRuntimeConfigurations(currentVersion, WAIT_TIMEOUT_STRING);
        if (result.version() != currentVersion) {
            cache = new VersionedValue<>(result.value().get(), result.version());
        }
    }

    public VersionedValue<Map<String, VersionedValue<ChainRuntimeConfiguration>>> readRuntimeConfigurations() {
        var result = readRuntimeConfigurations(0, "0");
        return new VersionedValue<>(result.value().get(), result.version());
    }

    private VersionedValue<Supplier<Map<String, VersionedValue<ChainRuntimeConfiguration>>>> readRuntimeConfigurations(
            long index, String waitTimeout) {
        String prefix = buildRuntimeConfigKeyPrefix();
        Pair<Long, List<KeyResponse>> response;
        try {
            response = consulClient.waitForKVChanges(prefix, false, index, waitTimeout);
        } catch (KVNotFoundException e) {
            log.debug("Consul has no chain runtime configurations under {}", prefix);
            return new VersionedValue<>(Collections::emptyMap, 0L);
        }
        return new VersionedValue<>(
            () -> response.getRight().stream()
                .map(this::processKeyResponse)
                .filter(p -> nonNull(p.getKey()) && nonNull(p.getValue()))
                .collect(Collectors.toMap(Pair::getKey, Pair::getValue)),
            response.getLeft()
        );
    }

    private Pair<String, VersionedValue<ChainRuntimeConfiguration>> processKeyResponse(KeyResponse keyResponse) {
        String chainId = parseChainId(keyResponse);
        if (isNull(chainId)) {
            log.error("Skip unknown KV (key={}) during parse chains runtime config: ", keyResponse.getKey());
            return Pair.of(null, null);
        }
        String value = keyResponse.getDecodedValue();
        try {
            ChainRuntimeConfiguration chainRuntimeConfiguration = runtimeConfigurationReader.readValue(value);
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

    private void ensureChainExists(String chainId) {
        chainFinderService.findById(chainId);
    }

    private Optional<ChainRuntimeConfiguration> getFromCache(String chainId) {
        return Optional.ofNullable(cache.value().get(chainId)).map(VersionedValue::value);
    }

    private void writeConfiguration(
        String chainId,
        ChainRuntimeConfiguration chainRuntimeConfiguration
    ) {
        consulClient.createOrUpdateKV(buildChainRuntimeConfigKey(chainId), chainRuntimeConfiguration);
    }

    private String buildRuntimeConfigKeyPrefix() {
        return consulKeysProperties.getPrefix()
            + consulKeysProperties.getEngineConfigRoot()
            + consulKeysProperties.getRuntimeConfigurations()
            + consulKeysProperties.getChains();
    }

    public String buildChainRuntimeConfigKey(String chainId) {
        return buildRuntimeConfigKeyPrefix() + "/" + chainId;
    }

    private void logAction(Chain chain, LogOperation operation) {
        actionLogger.logAction(ActionLog.builder()
            .entityType(EntityType.CHAIN_RUNTIME_PROPERTIES)
            .parentType(EntityType.CHAIN)
            .parentId(chain.getId())
            .parentName(chain.getName())
            .operation(operation)
            .build());
    }

    public String exportAsCustomResource(String resourceName) {
        Map<String, ChainRuntimeConfiguration> configurationMap = cache.value().entrySet().stream()
            .filter(entry -> nonNull(entry.getValue().value()))
            .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().value()));
        return chainRuntimeConfigurationResourceBuilder.build(resourceName, configurationMap);
    }
}
