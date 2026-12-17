package org.qubership.integration.platform.runtime.catalog.db.migration.postgresql.configs;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient.CasUpdate;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService.VersionedValue;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MoveMaskedFieldsToConsulTest {
    private static final String KEY = "/config/test/cip-engine-configurations/runtime-configurations/chains/chain";

    @Mock
    private ChainRuntimeConfigurationService configurationService;
    @Mock
    private ConsulClient consulClient;
    @Mock
    private Context context;
    @Mock
    private Connection connection;
    @Mock
    private Statement statement;
    @Mock
    private ResultSet rows;
    @Captor
    private ArgumentCaptor<List<CasUpdate>> updates;

    private final ObjectMapper objectMapper = new MapperAutoConfiguration().primaryObjectMapper();
    private V114_000__MoveMaskedFieldsToConsul migration;

    @BeforeEach
    void setUp() {
        migration = new V114_000__MoveMaskedFieldsToConsul(configurationService, consulClient, objectMapper);
    }

    @Test
    void registersOnlyWhenEnabled() {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(V114_000__MoveMaskedFieldsToConsul.class)
                .withBean(ChainRuntimeConfigurationService.class, () -> configurationService)
                .withBean(ConsulClient.class, () -> consulClient)
                .withBean("primaryObjectMapper", ObjectMapper.class, () -> objectMapper);

        runner.run(application -> assertThat(application).hasSingleBean(ConfigsJavaMigration.class));
        runner.withPropertyValues("cip.migrations.masked-fields-to-consul.enabled=false")
                .run(application -> assertThat(application).doesNotHaveBean(ConfigsJavaMigration.class));
    }

    @Test
    void skipsConsulWhenThereAreNoFields() throws Exception {
        prepareRows();

        migration.migrate(context);

        verifyNoInteractions(configurationService, consulClient);
    }

    @Test
    void mergesExactNamesAndCopiesExistingLoggingSettings() throws Exception {
        prepareRows("account", "token");
        String oldJson = """
                {"maskingEnabled":false,"dptEventsEnabled":false,"sessionsLoggingLevel":"INFO",
                "logLoggingLevel":"WARN","logPayload":["HEADERS"],"sessionLogDetails":"OFF",
                "maskedFields":[{"name":"token"},{"name":"Token"}]}
                """;
        readCurrent(objectMapper.readValue(oldJson, ChainRuntimeConfigurationImpl.class));
        when(configurationService.buildChainRuntimeConfigKey("chain")).thenReturn(KEY);

        migration.migrate(context);

        CasUpdate update = capturedUpdate();
        String expected = oldJson.replace("{\"name\":\"Token\"}", "{\"name\":\"Token\"},{\"name\":\"account\"}");
        assertThat(update.key()).isEqualTo(KEY.substring(1));
        assertThat(update.modifyIndex()).isEqualTo(8);
        assertThat(objectMapper.readTree(update.jsonValue())).isEqualTo(objectMapper.readTree(expected));
    }

    @Test
    void createsAMissingKeyWithOnlyMaskingFields() throws Exception {
        prepareRows("account", "account");
        when(configurationService.readRuntimeConfigurations()).thenReturn(new VersionedValue<>(Map.of(), 0));
        when(configurationService.buildChainRuntimeConfigKey("chain")).thenReturn(KEY);

        migration.migrate(context);

        CasUpdate update = capturedUpdate();
        assertThat(update.modifyIndex()).isZero();
        assertThat(objectMapper.readTree(update.jsonValue())).isEqualTo(
                objectMapper.readTree("{\"maskedFields\":[{\"name\":\"account\"}]}"));
    }

    @Test
    void skipsAnAlreadyMergedKey() throws Exception {
        prepareRows("account");
        readCurrent(objectMapper.readValue("{\"maskedFields\":[{\"name\":\"account\"}]}", ChainRuntimeConfigurationImpl.class));

        migration.migrate(context);

        verifyNoInteractions(consulClient);
    }

    @Test
    void abortsIfTheTargetConfigurationCannotBeRead() throws Exception {
        prepareRows("account");
        readCurrent(null);

        assertThatThrownBy(() -> migration.migrate(context)).hasMessageContaining("chain");
        verifyNoInteractions(consulClient);
    }

    private void readCurrent(ChainRuntimeConfiguration configuration) {
        when(configurationService.readRuntimeConfigurations())
                .thenReturn(new VersionedValue<>(Map.of("chain", new VersionedValue<>(configuration, 8)), 9));
    }

    private void prepareRows(String... names) throws Exception {
        when(context.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(rows);
        if (names.length == 0) {
            when(rows.next()).thenReturn(false);
        } else {
            Boolean[] remaining = new Boolean[names.length];
            Arrays.fill(remaining, true);
            remaining[names.length - 1] = false;
            when(rows.next()).thenReturn(true, remaining);
            when(rows.getString("chain_id")).thenReturn("chain");
            when(rows.getString("name")).thenReturn(names[0], Arrays.copyOfRange(names, 1, names.length));
        }
    }

    private CasUpdate capturedUpdate() {
        verify(consulClient).checkAndSetKVsInTransaction(updates.capture());
        assertThat(updates.getValue()).hasSize(1);
        return updates.getValue().getFirst();
    }
}
