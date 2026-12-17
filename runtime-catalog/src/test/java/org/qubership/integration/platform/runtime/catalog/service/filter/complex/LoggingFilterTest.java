package org.qubership.integration.platform.runtime.catalog.service.filter.complex;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.SessionsLoggingLevel;
import org.qubership.integration.platform.runtime.catalog.model.filter.FilterCondition;
import org.qubership.integration.platform.runtime.catalog.model.filter.FilterFeature;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.FilterRequestDTO;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LoggingFilterTest {

    @Mock
    private ChainRuntimeConfigurationService configurationService;

    @ParameterizedTest
    @CsvSource({"IN, OFF", "NOT_IN, DEBUG"})
    void matchesExplicitOffButExcludesChainsWithOnlyMaskedFields(FilterCondition condition, String value) {
        Chain masked = Chain.builder().id("masked").build();
        Chain off = Chain.builder().id("off").build();
        when(configurationService.getCachedConfigurations()).thenReturn(Map.of(
                masked.getId(), ChainRuntimeConfigurationImpl.builder()
                        .maskedFields(List.of(new MaskedFieldImpl("token"))).build(),
                off.getId(), ChainRuntimeConfigurationImpl.builder()
                        .sessionsLoggingLevel(SessionsLoggingLevel.OFF).build()));
        var request = new FilterRequestDTO(FilterFeature.LOGGING, condition, value);

        var matches = new LoggingFilter(configurationService).apply(List.of(masked, off), List.of(request));

        assertEquals(List.of("off"), matches.stream().map(Chain::getId).toList());
    }
}
