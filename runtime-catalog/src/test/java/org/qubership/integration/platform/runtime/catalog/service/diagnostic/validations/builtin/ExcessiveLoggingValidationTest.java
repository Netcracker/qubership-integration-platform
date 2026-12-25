package org.qubership.integration.platform.runtime.catalog.service.diagnostic.validations.builtin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.diagnostic.ValidationChainAlert;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExcessiveLoggingValidationTest {

    @Mock
    private ChainFinderService chainFinderService;
    @Mock
    private ChainRuntimeConfigurationService chainRuntimeConfigurationService;

    @Test
    void configWithoutSessionsLoggingLevelDoesNotStopTheRemainingChecks() throws Exception {
        when(chainRuntimeConfigurationService.getCachedConfigurations()).thenReturn(Map.of(
                "no-level", ChainRuntimeConfigurationImpl.builder().build(),
                "debug", ChainRuntimeConfigurationImpl.builder().sessionsLoggingLevel(SessionsLoggingLevel.DEBUG).build()));
        Chain debugChain = Chain.builder().id("debug").build();
        when(chainFinderService.tryFindById("debug")).thenReturn(Optional.of(debugChain));

        Collection<ValidationChainAlert> alerts = new ExcessiveLoggingValidation(chainFinderService, chainRuntimeConfigurationService).validate();

        assertEquals(1, alerts.size());
        assertEquals(debugChain, alerts.iterator().next().getChain());
    }
}
