package org.qubership.integration.platform.engine.camel.processors;

import org.apache.camel.CamelContext;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.Processor;
import org.apache.camel.Route;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.UnitOfWork;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.qubership.integration.platform.engine.service.debugger.util.SplitAsyncBranch;
import org.qubership.integration.platform.engine.util.log.ExtendedErrorLogger;
import org.qubership.integration.platform.engine.util.log.ExtendedErrorLoggerFactory;

import java.util.Arrays;
import java.util.List;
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

    @ParameterizedTest
    @CsvSource({"direct://branch-1-on-completion, branch-1", "direct:branch-2-on-completion?block=true, branch-2",
        "google-pubsub:proj:topic, route-1"})
    void shouldUseBranchIdOrSafeRouteId(String uri, String expectedId) {
        Exchange exchange = mock(Exchange.class);
        UnitOfWork unitOfWork = mock(UnitOfWork.class);
        Route route = mock(Route.class);
        Endpoint endpoint = mock(Endpoint.class);
        when(exchange.getUnitOfWork()).thenReturn(unitOfWork);
        when(unitOfWork.getRoute()).thenReturn(route);
        when(route.getEndpoint()).thenReturn(endpoint);
        when(endpoint.getEndpointBaseUri()).thenReturn(uri);
        if (!uri.startsWith("direct:")) {
            when(route.getRouteId()).thenReturn("route-1");
        }

        assertEquals(expectedId, SplitAsyncBranch.start(exchange).getId());
    }

    @Test
    void shouldDiscardInheritedStateWhenBranchLoggingIsDisabled() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        SplitAsyncBranch.start(parent);
        Exchange branch = parent.copy();
        camelContext.setDebugger(camelDebugger);
        when(camelDebugger.getDeploymentId()).thenReturn("dep-1");
        when(propertiesService.getProperties(branch, "dep-1")).thenReturn(dbgProperties);

        processor.process(branch);

        assertNull(SplitAsyncBranch.from(branch));
        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, SplitAsyncBranch.from(parent).status(parent));
    }

    @Test
    void shouldIgnoreParentExceptionButReportBranchFailure() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        IllegalArgumentException caught = new IllegalArgumentException("Parent failed");
        parent.setProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, caught);
        parent.setProperty(Properties.LAST_EXCEPTION, caught);
        Exchange branch = parent.copy();

        camelContext.setDebugger(camelDebugger);
        when(camelDebugger.getDeploymentId()).thenReturn("dep-1");
        when(propertiesService.getProperties(branch, "dep-1")).thenReturn(dbgProperties);
        var runtime = DeploymentRuntimeProperties.builder().logLoggingLevel(LogLoggingLevel.INFO).build();
        when(dbgProperties.getRuntimeProperties(branch)).thenReturn(runtime);
        when(chainLogger.isSplitAsyncLoggingEnabled(runtime)).thenReturn(true);
        processor.process(branch);

        Exchange completion = branch.copy();
        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, SplitAsyncBranch.from(completion).status(completion));
        assertEquals(caught, branch.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT));
        assertEquals(caught, branch.getProperty(Properties.LAST_EXCEPTION));
        branch.setProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, new IllegalStateException("Branch failed"));
        assertEquals(ExecutionStatus.COMPLETED_WITH_ERRORS, SplitAsyncBranch.from(branch).status(branch));
    }

    @Test
    void shouldStartBranchWithoutWarningsFromParentElements() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        new ChainStartProcessor().process(parent);
        parent.setProperty(Properties.ELEMENT_WARNING, true);
        new SessionWarningStatusProcessor().process(parent);
        Exchange branch = parent.copy();

        SplitAsyncBranch.start(branch);

        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, SplitAsyncBranch.from(branch).status(branch));
        assertEquals(ExecutionStatus.COMPLETED_WITH_WARNINGS, DebuggerUtils.extractExecutionStatus(parent));
    }

    @Test
    void shouldKeepWarningOnItsBranchAndInTheSession() throws Exception {
        Exchange parent = new DefaultExchange(camelContext);
        new ChainStartProcessor().process(parent);
        Exchange branch = parent.copy();
        Exchange sibling = parent.copy();
        SplitAsyncBranch.start(branch);
        SplitAsyncBranch.start(sibling);

        new SessionWarningStatusProcessor().process(branch);

        Exchange completion = branch.copy();
        assertEquals(ExecutionStatus.COMPLETED_WITH_WARNINGS, SplitAsyncBranch.from(completion).status(completion));
        assertEquals(ExecutionStatus.COMPLETED_NORMALLY, SplitAsyncBranch.from(sibling).status(sibling));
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

        when(chainLogger.isSplitAsyncLoggingEnabled(runtimeProperties)).thenReturn(true);
        processor.process(exchange);

        assertEquals(false, exchange.getProperty(Properties.IS_MAIN_EXCHANGE, Boolean.class));
        assertNull(exchange.getProperty(Properties.CHAIN_TIME_OUT_AFTER));
        verify(chainLogger).logSplitAsyncBranchStarted("unknown", 3);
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
            loggedEntries.add(Arrays.toString(args));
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
            Endpoint trigger = mock(Endpoint.class);
            when(trigger.getEndpointUri()).thenReturn("google-pubsub:orders?serviceAccountKey=" + sensitiveSecret);
            CountDownLatch branchesFinished = new CountDownLatch(2);
            List<String> observedFromEndpoints = new CopyOnWriteArrayList<>();
            Processor finishLogger = exchange -> {
                observedFromEndpoints.add(exchange.getFromEndpoint().getEndpointUri());
                int remaining = exchange.getProperty(
                        Properties.SESSION_ACTIVE_THREAD_COUNTER, AtomicInteger.class).decrementAndGet();
                SplitAsyncBranch branch = SplitAsyncBranch.from(exchange);
                realChainLogger.logSplitAsyncBranchFinished(branch.getId(), branch.status(exchange), remaining);
                branchesFinished.countDown();
            };

            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:orders")
                            .routeId("chain-1:OrdersChain:trigger-1")
                            .process(exchange -> {
                                exchange.getExchangeExtension().setFromEndpoint(trigger);
                                exchange.setProperty(Properties.IS_MAIN_EXCHANGE, true);
                                exchange.setProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, new AtomicInteger(3));
                            })
                            .wireTap("direct:branch-1-on-completion")
                            .wireTap("direct:branch-2-on-completion");

                    for (String id : List.of("branch-1", "branch-2")) {
                        from("direct:" + id + "-on-completion")
                                .onCompletion().process(finishLogger).end()
                                .process(realProcessor)
                                .to("direct:" + id);
                        from("direct:" + id).setBody(constant(id + "-done"));
                    }
                }
            });
            context.start();
            context.createProducerTemplate().sendBody("direct:orders", "payload");

            assertTrue(branchesFinished.await(5, TimeUnit.SECONDS), "Timed out waiting for async branches");
            assertEquals(2, observedFromEndpoints.size());
            for (int i = 0; i < observedFromEndpoints.size(); i++) {
                assertTrue(observedFromEndpoints.get(i).contains(sensitiveSecret), "Missing test secret in endpoint " + i);
            }
            assertEquals(Set.of("branch-1", "branch-2"), Set.copyOf(startedBranchIds));
            assertEquals(Set.of("branch-1", "branch-2"), Set.copyOf(finishedBranchIds));
            assertFalse(loggedEntries.isEmpty());
            for (int i = 0; i < loggedEntries.size(); i++) {
                String entry = loggedEntries.get(i);
                assertFalse(entry.contains(sensitiveSecret), "Secret in log entry " + i);
                assertFalse(entry.contains("serviceAccountKey"), "Credential key in log entry " + i);
            }
        }
    }
}
