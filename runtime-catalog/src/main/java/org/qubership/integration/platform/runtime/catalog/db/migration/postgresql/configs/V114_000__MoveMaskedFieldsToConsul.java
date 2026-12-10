package org.qubership.integration.platform.runtime.catalog.db.migration.postgresql.configs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.flywaydb.core.api.migration.Context;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient.CasUpdate;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService.VersionedValue;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@ConditionalOnProperty(name = "cip.migrations.masked-fields-to-consul.enabled", havingValue = "true", matchIfMissing = true)
@SuppressWarnings("checkstyle:TypeName")
public class V114_000__MoveMaskedFieldsToConsul extends ConfigsJavaMigration {
    private static final String SELECT_MASKED_FIELDS = """
            SELECT chain_id, name FROM masked_fields
            WHERE chain_id IS NOT NULL AND name IS NOT NULL
            ORDER BY chain_id, name
            """;

    private final ChainRuntimeConfigurationService configurationService;
    private final ConsulClient consulClient;
    private final ObjectMapper objectMapper;

    public V114_000__MoveMaskedFieldsToConsul(ChainRuntimeConfigurationService configurationService,
                                             ConsulClient consulClient,
                                             @Qualifier("primaryObjectMapper") ObjectMapper objectMapper) {
        this.configurationService = configurationService;
        this.consulClient = consulClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Map<String, List<String>> databaseFields = readMaskedFields(context.getConnection());
        if (databaseFields.isEmpty()) {
            return;
        }

        var existingConfigurations = configurationService.readRuntimeConfigurations().value();
        List<CasUpdate> updates = new ArrayList<>();
        for (var entry : databaseFields.entrySet()) {
            String chainId = entry.getKey();
            var existing = existingConfigurations.getOrDefault(chainId,
                    new VersionedValue<>(new ChainRuntimeConfigurationImpl(), 0));
            ChainRuntimeConfiguration configuration = existing.value();
            if (configuration == null) {
                throw new IllegalStateException("Cannot read the Consul runtime configuration for chain " + chainId);
            }

            List<MaskedField> currentFields = Optional.ofNullable(configuration.getMaskedFields())
                    .map(ArrayList::new)
                    .orElseGet(ArrayList::new);
            List<MaskedField> mergedFields = mergeFields(currentFields, entry.getValue());
            if (!mergedFields.equals(currentFields)) {
                var updated = configuration.toBuilder().maskedFields(mergedFields).build();
                String key = StringUtils.removeStart(configurationService.buildChainRuntimeConfigKey(chainId), "/");
                updates.add(new CasUpdate(key, objectMapper.writeValueAsString(updated), existing.version()));
            }
        }
        if (!updates.isEmpty()) {
            consulClient.checkAndSetKVsInTransaction(updates);
        }
    }

    private static Map<String, List<String>> readMaskedFields(Connection connection) throws SQLException {
        Map<String, List<String>> fieldsByChain = new LinkedHashMap<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(SELECT_MASKED_FIELDS)) {
            while (rows.next()) {
                fieldsByChain.computeIfAbsent(rows.getString("chain_id"), chainId -> new ArrayList<>())
                        .add(rows.getString("name"));
            }
        }
        return fieldsByChain;
    }

    private static List<MaskedField> mergeFields(List<MaskedField> currentFields, List<String> databaseNames) {
        Map<String, MaskedField> byName = new LinkedHashMap<>();
        currentFields.forEach(field -> byName.putIfAbsent(field.getName(), field));
        databaseNames.forEach(name -> byName.computeIfAbsent(name, MaskedFieldImpl::new));
        return List.copyOf(byName.values());
    }
}
