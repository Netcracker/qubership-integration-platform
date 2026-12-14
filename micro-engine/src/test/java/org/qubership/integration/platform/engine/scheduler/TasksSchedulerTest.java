package org.qubership.integration.platform.engine.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.consul.KVNotFoundException;
import org.qubership.integration.platform.engine.consul.updates.UpdateGetterHelper;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimeConfigurationCombiner;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

// ChainRuntimeConfigurationListener runs this read before the routes start, so a failure must not stop the engine.
@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class TasksSchedulerTest {

    private final TasksScheduler scheduler = new TasksScheduler();

    @Mock
    private UpdateGetterHelper<Map<String, ChainRuntimeConfiguration>> runtimeConfigurationGetter;

    private final ChainRuntimeConfigurationService runtimeConfigurationService =
            new ChainRuntimeConfigurationService(new ChainRuntimeConfigurationCombiner());

    @BeforeEach
    void setUp() {
        scheduler.chainRuntimeConfigurationUpdateGetter = runtimeConfigurationGetter;
        scheduler.chainRuntimeConfigurationService = runtimeConfigurationService;
    }

    @Test
    void shouldNotThrowWhenRuntimeConfigurationReadFails() {
        doThrow(new RuntimeException("Consul is unreachable")).when(runtimeConfigurationGetter).checkForUpdates(any());

        assertDoesNotThrow(scheduler::checkChainRuntimeConfiguration);
    }

    @Test
    void shouldRestoreBuiltInSettingsWhenConsulPrefixBecomesEmpty() {
        runtimeConfigurationService.updateRuntimeConfigurations(Map.of("chain", ChainRuntimeConfiguration.builder()
                .sessionsLoggingLevel(SessionsLoggingLevel.DEBUG)
                .build()));
        doThrow(new KVNotFoundException()).when(runtimeConfigurationGetter).checkForUpdates(any());

        scheduler.checkChainRuntimeConfiguration();

        assertEquals(SessionsLoggingLevel.OFF,
                runtimeConfigurationService.getEffectiveRuntimeConfiguration("chain").getSessionsLoggingLevel());
    }
}
