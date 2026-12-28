package org.qubership.integration.platform.engine.camel.processors.session;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.deployment.properties.CamelDebuggerProperties;
import org.qubership.integration.platform.engine.model.deployment.properties.DeploymentRuntimeProperties;
import org.qubership.integration.platform.engine.model.logging.LogLoggingLevel;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.service.debugger.CamelDebuggerPropertiesService;
import org.qubership.integration.platform.engine.service.debugger.logging.AbstractChainLogger;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ActiveThreadCounterIncrementerTest {

    @Mock
    private CamelDebuggerPropertiesService propertiesService;

    @Mock
    private AbstractChainLogger chainLogger;

    @Mock
    private CamelDebugger camelDebugger;

    @Mock
    private CamelDebuggerProperties dbgProperties;

    private CamelContext camelContext;
    private ActiveThreadCounterIncrementer processor;

    @BeforeEach
    void setUp() {
        camelContext = new DefaultCamelContext();
        processor = new ActiveThreadCounterIncrementer(propertiesService, chainLogger);
    }

    @AfterEach
    void tearDown() throws Exception {
        camelContext.close();
    }

    @Test
    void incrementsCounterAndDelegatesScheduleLoggingWhenCamelDebuggerActive() throws Exception {
        camelContext.setDebugger(camelDebugger);
        Exchange exchange = new DefaultExchange(camelContext);
        AtomicInteger counter = new AtomicInteger(1);
        exchange.setProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, counter);
        DeploymentRuntimeProperties runtimeProperties = DeploymentRuntimeProperties.builder()
                .logLoggingLevel(LogLoggingLevel.INFO)
                .build();
        when(camelDebugger.getDeploymentId()).thenReturn("dep-1");
        when(propertiesService.getProperties(exchange, "dep-1")).thenReturn(dbgProperties);
        when(dbgProperties.getRuntimeProperties(exchange)).thenReturn(runtimeProperties);

        processor.process(exchange);

        assertEquals(2, counter.get());
        verify(chainLogger).logSplitAsyncBranchScheduled(runtimeProperties, 2);
    }

    @Test
    void incrementsCounterWithoutLoggingWhenDebuggerAbsent() throws Exception {
        Exchange exchange = new DefaultExchange(camelContext);
        AtomicInteger counter = new AtomicInteger(2);
        exchange.setProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, counter);

        processor.process(exchange);

        assertEquals(3, counter.get());
        verifyNoInteractions(propertiesService, chainLogger);
    }
}
