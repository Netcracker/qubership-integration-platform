package org.qubership.integration.platform.engine.camel.processors;

import org.apache.camel.CamelContext;
import org.apache.camel.Consumer;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.Processor;
import org.apache.camel.Producer;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.support.DefaultComponent;
import org.apache.camel.support.DefaultConsumer;
import org.apache.camel.support.DefaultEndpoint;
import org.apache.camel.support.DefaultExchange;
import org.apache.camel.support.DefaultProducer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.processors.session.ActiveThreadCounterIncrementer;
import org.qubership.integration.platform.engine.camel.processors.session.ChainStartProcessor;
import org.qubership.integration.platform.engine.camel.processors.session.SessionWarningStatusProcessor;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.deployment.properties.CamelDebuggerProperties;
import org.qubership.integration.platform.engine.model.deployment.properties.DeploymentRuntimeProperties;
import org.qubership.integration.platform.engine.model.logging.LogLoggingLevel;
import org.qubership.integration.platform.engine.service.ExecutionStatus;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.service.debugger.CamelDebuggerPropertiesService;
import org.qubership.integration.platform.engine.service.debugger.logging.AbstractChainLogger;
import org.qubership.integration.platform.engine.service.debugger.logging.ChainLogger;
import org.qubership.integration.platform.engine.service.debugger.tracing.TracingService;
import org.qubership.integration.platform.engine.service.debugger.util.DebuggerUtils;
import org.qubership.integration.platform.engine.util.log.ExtendedErrorLogger;
import org.qubership.integration.platform.engine.util.log.ExtendedErrorLoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SplitAsyncProcessorTest {

    @Mock
    private CamelDebuggerPropertiesService propertiesService;

    @Mock
    private AbstractChainLogger chainLogger;

    @Mock
    private CamelDebugger camelDebugger;

    @Mock
    private CamelDebuggerProperties dbgProperties;

    private CamelContext camelContext;
    private SplitAsyncProcessor processor;

    @BeforeEach
    void setUp() {
        camelContext = new DefaultCamelContext();
        processor = new SplitAsyncProcessor(propertiesService, chainLogger);
    }

    @AfterEach
    void tearDown() throws Exception {
        camelContext.close();
    }

    @Test
    void shouldCountAndStartBranchWithoutInjectedLoggers() throws Exception {
        Exchange exchange = new DefaultExchange(camelContext);
        new ChainStartProcessor().process(exchange);
        exchange.setProperty(Properties.CHAIN_TIME_OUT_AFTER, 1000);

        new ActiveThreadCounterIncrementer().process(exchange);
        new SplitAsyncProcessor().process(exchange);

        assertEquals(2, exchange.getProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, AtomicInteger.class).get());
        assertEquals(false, exchange.getProperty(Properties.IS_MAIN_EXCHANGE, Boolean.class));
        assertNull(exchange.getProperty(Properties.CHAIN_TIME_OUT_AFTER));
    }

    @Test
    void shouldIgnoreParentExceptionButReportBranchFailure() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        IllegalArgumentException caught = new IllegalArgumentException("Parent failed");
        parent.setProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, caught);
        parent.setProperty(Properties.LAST_EXCEPTION, caught);
        Exchange branch = parent.copy();

        processor.process(branch);

        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, DebuggerUtils.extractBranchStatus(branch.copy()));
        assertEquals(caught, branch.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT));
        branch.setProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, new IllegalStateException("Branch failed"));
        assertEquals(ExecutionStatus.COMPLETED_WITH_ERRORS, DebuggerUtils.extractBranchStatus(branch.copy()));
    }

    @Test
    void shouldStartBranchWithoutWarningsFromParentElements() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        new ChainStartProcessor().process(parent);
        parent.setProperty(Properties.ELEMENT_WARNING, true);
        new SessionWarningStatusProcessor().process(parent);
        Exchange branch = parent.copy();

        processor.process(branch);

        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, DebuggerUtils.extractBranchStatus(branch));
        assertEquals(ExecutionStatus.COMPLETED_WITH_WARNINGS, DebuggerUtils.extractExecutionStatus(parent));
    }

    @Test
    void shouldKeepWarningOnItsBranchAndInTheSession() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        new ChainStartProcessor().process(parent);
        Exchange branch = parent.copy();
        Exchange sibling = parent.copy();
        processor.process(branch);
        processor.process(sibling);

        new SessionWarningStatusProcessor().process(branch);

        assertEquals(ExecutionStatus.COMPLETED_WITH_WARNINGS, DebuggerUtils.extractBranchStatus(branch.copy()));
        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, DebuggerUtils.extractBranchStatus(sibling));
        assertEquals(ExecutionStatus.COMPLETED_WITH_WARNINGS, DebuggerUtils.extractExecutionStatus(parent));
    }

    @Test
    void marksExchangeNonMainRemovesTimeoutAndDelegatesStartLogging() throws Exception {
        camelContext.setDebugger(camelDebugger);
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.setProperty(Properties.IS_MAIN_EXCHANGE, true);
        exchange.setProperty(Properties.CHAIN_TIME_OUT_AFTER, 30000L);
        exchange.setProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, new AtomicInteger(3));
        DeploymentRuntimeProperties runtimeProperties = DeploymentRuntimeProperties.builder()
                .logLoggingLevel(LogLoggingLevel.INFO)
                .build();
        when(camelDebugger.getDeploymentId()).thenReturn("dep-1");
        when(propertiesService.getProperties(exchange, "dep-1")).thenReturn(dbgProperties);
        when(dbgProperties.getRuntimeProperties(exchange)).thenReturn(runtimeProperties);

        processor.process(exchange);

        assertEquals(false, exchange.getProperty(Properties.IS_MAIN_EXCHANGE, Boolean.class));
        assertNull(exchange.getProperty(Properties.CHAIN_TIME_OUT_AFTER));
        verify(chainLogger).logSplitAsyncBranchStarted(exchange, runtimeProperties, 3);
    }

    @Test
    void updatesPropertiesWithoutLoggingWhenDebuggerAbsent() throws Exception {
        Exchange exchange = new DefaultExchange(camelContext);
        exchange.setProperty(Properties.IS_MAIN_EXCHANGE, true);
        exchange.setProperty(Properties.CHAIN_TIME_OUT_AFTER, 30000L);

        processor.process(exchange);

        assertEquals(false, exchange.getProperty(Properties.IS_MAIN_EXCHANGE, Boolean.class));
        assertNull(exchange.getProperty(Properties.CHAIN_TIME_OUT_AFTER));
        verifyNoInteractions(propertiesService, chainLogger);
    }

    @Test
    void logsDistinctBranchIdsWithoutLeakingSensitiveTriggerUriAcrossWireTapBranches() throws Exception {
        String sensitiveSecret = "SUPER_SECRET_KEY_VALUE";
        DeploymentRuntimeProperties infoProperties = DeploymentRuntimeProperties.builder()
                .logLoggingLevel(LogLoggingLevel.INFO)
                .build();
        ExtendedErrorLogger extendedErrorLogger = mock(ExtendedErrorLogger.class);
        when(extendedErrorLogger.isInfoEnabled()).thenReturn(true);
        List<String> loggedEntries = new CopyOnWriteArrayList<>();
        List<String> startedBranchIds = new CopyOnWriteArrayList<>();
        List<String> finishedBranchIds = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            String format = invocation.getArgument(0);
            Object[] args = invocation.getArguments();
            StringBuilder rendered = new StringBuilder(format);
            for (int i = 1; i < args.length; i++) {
                rendered.append('|').append(args[i]);
            }
            loggedEntries.add(rendered.toString());
            if (format.startsWith("Split Async branch '{}' started")) {
                startedBranchIds.add(String.valueOf(args[1]));
            } else if (format.startsWith("Split Async branch '{}' finished")) {
                finishedBranchIds.add(String.valueOf(args[1]));
            }
            return null;
        }).when(extendedErrorLogger).info(anyString(), any(Object[].class));

        when(camelDebugger.getDeploymentId()).thenReturn("dep-1");
        when(propertiesService.getProperties(any(), anyString())).thenReturn(dbgProperties);
        when(dbgProperties.getRuntimeProperties(any())).thenReturn(infoProperties);

        try (MockedStatic<ExtendedErrorLoggerFactory> loggerFactory = mockStatic(ExtendedErrorLoggerFactory.class);
             CamelContext context = new DefaultCamelContext()) {
            loggerFactory.when(() -> ExtendedErrorLoggerFactory.getLogger(any(Class.class)))
                    .thenReturn(extendedErrorLogger);
            ChainLogger realChainLogger = new ChainLogger(mock(TracingService.class), Optional.empty());
            SplitAsyncProcessor realProcessor = new SplitAsyncProcessor(propertiesService, realChainLogger);
            context.setDebugger(camelDebugger);
            context.addComponent("sensitive-trigger", new DefaultComponent() {
                @Override
                protected Endpoint createEndpoint(String uri, String remaining, Map<String, Object> parameters) {
                    parameters.clear();
                    return new DefaultEndpoint(uri, this) {
                        private Processor consumerProcessor;

                        @Override
                        public Producer createProducer() {
                            return new DefaultProducer(this) {
                                @Override
                                public void process(Exchange exchange) throws Exception {
                                    consumerProcessor.process(exchange);
                                }
                            };
                        }

                        @Override
                        public Consumer createConsumer(Processor consumerProcessor) {
                            this.consumerProcessor = consumerProcessor;
                            return new DefaultConsumer(this, consumerProcessor);
                        }
                    };
                }
            });

            CountDownLatch branchesFinished = new CountDownLatch(2);
            List<String> observedFromEndpoints = new CopyOnWriteArrayList<>();
            Processor finishLogger = exchange -> {
                observedFromEndpoints.add(exchange.getFromEndpoint().getEndpointUri());
                int remaining = exchange.getProperty(
                        Properties.SESSION_ACTIVE_THREAD_COUNTER, AtomicInteger.class).decrementAndGet();
                realChainLogger.logSplitAsyncBranchFinished(
                        exchange, infoProperties, ExecutionStatus.COMPLETED_NORMALLY, remaining);
                branchesFinished.countDown();
            };

            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("sensitive-trigger:orders?serviceAccountKey=base64:" + sensitiveSecret)
                            .routeId("chain-1:OrdersChain:trigger-1")
                            .process(exchange -> {
                                exchange.setProperty(Properties.IS_MAIN_EXCHANGE, true);
                                exchange.setProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, new AtomicInteger(3));
                            })
                            .wireTap("direct:branch-1-on-completion")
                            .wireTap("direct:branch-2-on-completion");

                    from("direct:branch-1-on-completion")
                            .onCompletion()
                                .process(finishLogger)
                            .end()
                            .process(realProcessor)
                            .to("direct:branch-1");
                    from("direct:branch-1").setBody(constant("branch-1-done"));

                    from("direct:branch-2-on-completion")
                            .onCompletion()
                                .process(finishLogger)
                            .end()
                            .process(realProcessor)
                            .to("direct:branch-2");
                    from("direct:branch-2").setBody(constant("branch-2-done"));
                }
            });
            context.start();

            context.createProducerTemplate().sendBody(
                    "sensitive-trigger:orders?serviceAccountKey=base64:" + sensitiveSecret, "payload");

            assertTrue(branchesFinished.await(5, TimeUnit.SECONDS), "Timed out waiting for async branches");
            assertEquals(2, observedFromEndpoints.size());
            assertTrue(observedFromEndpoints.stream().allMatch(uri -> uri.contains(sensitiveSecret)));
            assertEquals(Set.of("branch-1", "branch-2"), Set.copyOf(startedBranchIds));
            assertEquals(Set.of("branch-1", "branch-2"), Set.copyOf(finishedBranchIds));
            assertFalse(loggedEntries.isEmpty());
            assertTrue(loggedEntries.stream()
                    .noneMatch(entry -> entry.contains(sensitiveSecret) || entry.contains("serviceAccountKey")));
        }
    }
}
