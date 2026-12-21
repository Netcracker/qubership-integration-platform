package org.qubership.integration.platform.runtime.catalog.db.migration.postgresql.configs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.configuration.datasource.FlywayInitializer;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.consul.exception.KVNotFoundException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.TxnConflictException;
import org.qubership.integration.platform.runtime.catalog.model.consul.KeyResponse;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationResourceBuilder;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class MaskedFieldsMigrationIntegrationTest {
    private static final String PREFIX = "/config/test/cip-engine-configurations/runtime-configurations/chains";
    private final ObjectMapper objectMapper = new MapperAutoConfiguration().primaryObjectMapper();

    @Test
    void upgradesExistingDataAfterDeferralAndALaterBatchConflict() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17.2");
             var consul = new GenericContainer<>("hashicorp/consul:2.1.0")
                     .withExposedPorts(8500).withCommand("agent", "-dev", "-client=0.0.0.0")) {
            postgres.start();
            consul.start();
            String consulUrl = "http://" + consul.getHost() + ":" + consul.getMappedPort(8500);
            var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var jdbc = new JdbcTemplate(dataSource);
            var restTemplate = new RestTemplate();
            var writer = new RestTemplate();
            var transactionCount = new AtomicInteger();
            restTemplate.getInterceptors().add((request, body, execution) -> {
                if (request.getURI().getPath().equals("/v1/txn") && transactionCount.incrementAndGet() == 2) {
                    writer.put(consulUrl + "/v1/kv" + PREFIX + "/chain-64", "{\"sessionsLoggingLevel\":\"DEBUG\"}");
                }
                return execution.execute(request, body);
            });
            ConsulClient client = new ConsulClient(restTemplate, consulUrl, objectMapper);
            ApplicationContextRunner runner = contextRunner(dataSource, client);
            var disabled = runner.withPropertyValues("cip.migrations.masked-fields-to-consul.enabled=false");
            disabled.run(context -> assertThat(context).hasNotFailed());
            seedRows(jdbc);
            writer.put(consulUrl + "/v1/kv" + PREFIX + "/chain-00", """
                    {"maskingEnabled":false,"sessionsLoggingLevel":"INFO","maskedFields":[{"name":"token"}]}
                    """);
            writer.put(consulUrl + "/v1/kv" + PREFIX + "/chain-64", "{\"sessionsLoggingLevel\":\"OFF\"}");

            disabled.run(context -> assertThat(context).hasNotFailed());
            assertThat(transactionCount.get()).isZero();
            assertThat(appliedMigrationCount(jdbc)).isZero();

            runner.run(context -> assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(HttpClientErrorException.Conflict.class)
                    .hasStackTraceContaining(TxnConflictException.class.getName()));
            assertThat(appliedMigrationCount(jdbc)).isZero();
            assertThat(transactionCount.get()).isEqualTo(2);
            KeyResponse firstBatch = readKey(client, "chain-00");
            assertThat(parse(firstBatch)).isEqualTo(objectMapper.readTree("""
                    {"maskingEnabled":false,"sessionsLoggingLevel":"INFO",
                    "maskedFields":[{"name":"token"},{"name":"account"}]}
                    """));
            assertThat(parse(readKey(client, "chain-01"))).isEqualTo(objectMapper.readTree("""
                    {"maskedFields":[{"name":"account"}]}
                    """));
            assertThat(parse(readKey(client, "chain-64"))).isEqualTo(objectMapper.readTree("""
                    {"sessionsLoggingLevel":"DEBUG"}
                    """));
            assertThatThrownBy(() -> readKey(client, "snapshot-chain")).isInstanceOf(KVNotFoundException.class);

            runner.run(context -> assertThat(context).hasNotFailed());
            assertThat(transactionCount.get()).isEqualTo(3);
            assertThat(appliedMigrationCount(jdbc)).isEqualTo(1);
            assertThat(readKey(client, "chain-00").getModifyIndex()).isEqualTo(firstBatch.getModifyIndex());
            assertThat(parse(readKey(client, "chain-64"))).isEqualTo(objectMapper.readTree("""
                    {"sessionsLoggingLevel":"DEBUG","maskedFields":[{"name":"account"}]}
                    """));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM catalog.masked_fields", Integer.class)).isEqualTo(66);
        }
    }

    private ApplicationContextRunner contextRunner(DataSource dataSource, ConsulClient client) {
        return new ApplicationContextRunner()
                .withUserConfiguration(FlywayInitializer.class, ChainRuntimeConfigurationService.class,
                        ChainRuntimeConfigurationResourceBuilder.class, V114_000__MoveMaskedFieldsToConsul.class)
                .withBean("configsDataSource", DataSource.class, () -> dataSource)
                .withBean("primaryObjectMapper", ObjectMapper.class, () -> objectMapper)
                .withBean(ChainFinderService.class, () -> mock(ChainFinderService.class))
                .withBean(ActionsLogService.class, () -> mock(ActionsLogService.class))
                .withBean(ConsulKeysProperties.class, MaskedFieldsMigrationIntegrationTest::consulKeys)
                .withBean(ConsulClient.class, () -> client)
                .withPropertyValues(
                        "cip.standalone=true",
                        "consul.token=test",
                        "db.flyway.configs-datasource.schemas=catalog",
                        "db.flyway.configs-datasource.defaultSchema=catalog",
                        "db.flyway.configs-datasource.locations=classpath:db/migration/postgresql/configs",
                        "db.flyway.configs-datasource.placeholders.abacResourceType=chain");
    }

    private static ConsulKeysProperties consulKeys() {
        ConsulKeysProperties keys = new ConsulKeysProperties();
        keys.setPrefix("/config/test");
        keys.setEngineConfigRoot("/cip-engine-configurations");
        keys.setRuntimeConfigurations("/runtime-configurations");
        keys.setChains("/chains");
        return keys;
    }

    private static void seedRows(JdbcTemplate jdbc) {
        for (int index = 0; index < 65; index++) {
            String chain = String.format(Locale.ROOT, "chain-%02d", index);
            jdbc.update("INSERT INTO catalog.chains (id) VALUES (?)", chain);
            jdbc.update("INSERT INTO catalog.masked_fields (id, chain_id, name) VALUES (?, ?, ?)", chain, chain, "account");
        }
        jdbc.update("INSERT INTO catalog.chains (id) VALUES ('snapshot-chain')");
        jdbc.update("INSERT INTO catalog.snapshots (id, chain_id) VALUES ('snapshot', 'snapshot-chain')");
        jdbc.update("INSERT INTO catalog.masked_fields (id, snapshot_id, name) VALUES ('old', 'snapshot', 'retired')");
    }

    private static int appliedMigrationCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM catalog.flyway_schema_history WHERE version = '114.000' AND success",
                Integer.class);
    }

    private static KeyResponse readKey(ConsulClient client, String chainId) {
        return client.getKV(PREFIX + "/" + chainId, false).getFirst();
    }

    private JsonNode parse(KeyResponse response) throws Exception {
        return objectMapper.readTree(response.getDecodedValue());
    }
}
