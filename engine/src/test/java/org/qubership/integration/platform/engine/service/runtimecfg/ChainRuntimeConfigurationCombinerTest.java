package org.qubership.integration.platform.engine.service.runtimecfg;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class ChainRuntimeConfigurationCombinerTest {
    private final ChainRuntimeConfigurationCombiner combiner = new ChainRuntimeConfigurationCombiner();

    @Test
    void returnsNullWhenBothConfigurationsAreAbsent() {
        assertNull(combiner.mergeNullable(null, null));
    }

    @Test
    void returnsTheOnlyConfigurationFromEitherPosition() {
        ChainRuntimeConfiguration configuration = ChainRuntimeConfiguration.builder().maskingEnabled(true).build();

        assertSame(configuration, combiner.mergeNullable(null, configuration));
        assertSame(configuration, combiner.mergeNullable(configuration, null));
    }

    @Test
    void overridesProvidedFieldsAndInheritsOmittedFields() {
        ChainRuntimeConfiguration defaults = ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.INFO)
            .maskingEnabled(true)
            .build();
        ChainRuntimeConfiguration override = ChainRuntimeConfiguration.builder().maskingEnabled(false).build();

        assertEquals(defaults.toBuilder().maskingEnabled(false).build(), combiner.mergeNullable(defaults, override));
    }
}
