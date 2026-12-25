package org.qubership.integration.platform.engine.model.logging;

import org.apache.camel.Exchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChainRuntimeConfigurationTest {
    @ParameterizedTest
    @CsvSource({
        ", , INFO",
        "true, , DEBUG",
        "false, true, DEBUG",
        "true, false, INFO",
        "true, invalid, INFO"
    })
    void tracePropertyOverridesTheHeaderWhenChoosingTheSessionLevel(
            Boolean header, String property, SessionsLoggingLevel expected) {
        ChainRuntimeConfiguration configuration = ChainRuntimeConfiguration.builder()
            .sessionsLoggingLevel(SessionsLoggingLevel.INFO)
            .build();
        Exchange exchange = new DefaultExchange(new DefaultCamelContext());
        exchange.getMessage().setHeader(CamelConstants.Headers.TRACE_ME, header);
        exchange.setProperty(CamelConstants.Properties.TRACE_ME, property);

        assertEquals(expected, configuration.calculateSessionLevel(exchange));
    }

    @ParameterizedTest
    @CsvSource({
        ", , false, false",
        "true, false, true, false",
        "false, true, false, true"
    })
    void enablesMaskingAndDptEventsIndependently(
            Boolean masking, Boolean dptEvents, boolean expectedMasking, boolean expectedDptEvents) {
        ChainRuntimeConfiguration configuration = ChainRuntimeConfiguration.builder()
            .maskingEnabled(masking)
            .dptEventsEnabled(dptEvents)
            .build();

        assertEquals(expectedMasking, configuration.isMaskingEnabled());
        assertEquals(expectedDptEvents, configuration.isDptEventsEnabled());
    }
}
