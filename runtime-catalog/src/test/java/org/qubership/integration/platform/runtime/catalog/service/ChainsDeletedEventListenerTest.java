package org.qubership.integration.platform.runtime.catalog.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.configuration.ConsulKeysProperties;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient;
import org.qubership.integration.platform.runtime.catalog.events.ChainsDeletedEvent;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationResourceBuilder;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(ChainsDeletedEventListenerTest.Config.class)
class ChainsDeletedEventListenerTest {
    private static final String CHAINS_KEY = "/config/test/engine-config/runtime-configurations/chains";

    @MockitoBean
    ConsulClient consulClient;
    @MockitoBean
    ActionsLogService actionsLogService;
    @MockitoBean
    ChainFinderService chainFinderService;

    @Autowired
    ApplicationEventPublisher publisher;
    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void deletesCustomPropertiesAfterCommit() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publishEvent(new ChainsDeletedEvent(List.of("first", "second")));
            verifyNoInteractions(consulClient);
        });

        verify(consulClient).deleteKey(CHAINS_KEY + "/first");
        verify(consulClient).deleteKey(CHAINS_KEY + "/second");
    }

    @Test
    void keepsCustomPropertiesOnRollback() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publishEvent(new ChainsDeletedEvent(List.of("kept")));
            status.setRollbackOnly();
        });

        verifyNoInteractions(consulClient);
    }

    @Test
    void consulFailureDoesNotFailCommittedDeletion() {
        doThrow(new IllegalStateException("Consul is unavailable")).when(consulClient).deleteKey(CHAINS_KEY + "/orphan");

        assertDoesNotThrow(() -> new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> publisher.publishEvent(new ChainsDeletedEvent(List.of("orphan")))));
        verify(consulClient).deleteKey(CHAINS_KEY + "/orphan");
    }

    @Configuration
    @EnableTransactionManagement
    @Import({ChainRuntimeConfigurationService.class, ChainRuntimeConfigurationResourceBuilder.class})
    static class Config {
        @Bean
        ObjectMapper primaryObjectMapper() {
            return new MapperAutoConfiguration().primaryObjectMapper();
        }

        @Bean
        ConsulKeysProperties consulKeysProperties() {
            ConsulKeysProperties properties = new ConsulKeysProperties();
            properties.setPrefix("/config/test");
            properties.setEngineConfigRoot("/engine-config");
            properties.setRuntimeConfigurations("/runtime-configurations");
            properties.setChains("/chains");
            return properties;
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                }
            };
        }
    }
}
