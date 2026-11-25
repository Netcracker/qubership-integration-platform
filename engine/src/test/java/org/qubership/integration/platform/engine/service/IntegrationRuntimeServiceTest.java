package org.qubership.integration.platform.engine.service;

import groovy.lang.GroovyShell;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.ChoiceDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.RoutesDefinition;
import org.apache.camel.model.ScriptDefinition;
import org.apache.camel.model.WhenDefinition;
import org.apache.camel.model.language.GroovyExpression;
import org.apache.camel.model.language.SimpleExpression;
import org.apache.camel.observation.MicrometerObservationTracer;
import org.apache.camel.spring.SpringCamelContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.qubership.integration.platform.engine.camel.converters.FormDataConverter;
import org.qubership.integration.platform.engine.camel.converters.SecurityAccessPolicyConverter;
import org.qubership.integration.platform.engine.camel.history.FilteringMessageHistoryFactory.FilteringEntity;
import org.qubership.integration.platform.engine.cloudcore.maas.MaasService;
import org.qubership.integration.platform.engine.configuration.ServerConfiguration;
import org.qubership.integration.platform.engine.configuration.TracingConfiguration;
import org.qubership.integration.platform.engine.consul.DeploymentReadinessService;
import org.qubership.integration.platform.engine.consul.EngineStateReporter;
import org.qubership.integration.platform.engine.errorhandling.RouteRegistrationException;
import org.qubership.integration.platform.engine.errorhandling.errorcode.ErrorCodePrefix;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentConfiguration;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentUpdate;
import org.qubership.integration.platform.engine.model.deployment.update.DeploymentsUpdate;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.service.debugger.CamelDebuggerPropertiesService;
import org.qubership.integration.platform.engine.service.debugger.metrics.MetricsStore;
import org.qubership.integration.platform.engine.service.deployment.processing.DeploymentProcessingService;
import org.qubership.integration.platform.engine.service.externallibrary.ExternalLibraryGroovyShellFactory;
import org.qubership.integration.platform.engine.service.externallibrary.ExternalLibraryService;
import org.qubership.integration.platform.engine.service.externallibrary.GroovyLanguageWithResettableCache;
import org.springframework.beans.factory.ObjectFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IntegrationRuntimeServiceTest {

    private DeploymentProcessingService deploymentProcessingService;
    private QuartzSchedulerService quartzSchedulerService;
    private ExternalLibraryGroovyShellFactory groovyShellFactory;
    private CamelDebuggerPropertiesService debuggerPropertiesService;
    private EngineStateReporter engineStateReporter;
    private Executor deploymentExecutor;
    private IntegrationRuntimeService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        deploymentProcessingService = mock(DeploymentProcessingService.class);
        quartzSchedulerService = mock(QuartzSchedulerService.class);
        groovyShellFactory = mock(ExternalLibraryGroovyShellFactory.class);
        debuggerPropertiesService = mock(CamelDebuggerPropertiesService.class);
        engineStateReporter = mock(EngineStateReporter.class);
        deploymentExecutor = mock(Executor.class);
        service = new IntegrationRuntimeService(
                mock(ServerConfiguration.class),
                quartzSchedulerService,
                mock(TracingConfiguration.class),
                groovyShellFactory,
                mock(MetricsStore.class),
                mock(ExternalLibraryService.class),
                mock(MaasService.class),
                Optional.empty(),
                mock(VariablesService.class),
                engineStateReporter,
                deploymentExecutor,
                debuggerPropertiesService,
                0,
                (Predicate<FilteringEntity>) mock(Predicate.class),
                mock(DeploymentReadinessService.class),
                deploymentProcessingService,
                mock(FormDataConverter.class),
                mock(SecurityAccessPolicyConverter.class),
                (ObjectFactory<CamelDebugger>) mock(ObjectFactory.class),
                (ObjectFactory<MicrometerObservationTracer>) mock(ObjectFactory.class));
    }

    @Test
    void refreshesRuntimeSettingsBeforeDispatchingDeploymentRetries() throws Exception {
        DeploymentUpdate deployment = DeploymentUpdate.builder()
                .deploymentInfo(DeploymentInfo.builder().deploymentId("d1").chainId("c1").createdWhen(1L).build())
                .build();
        doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(deploymentExecutor).execute(any());

        service.processAndUpdateState(DeploymentsUpdate.builder().update(List.of(deployment)).build(), true);

        var calls = inOrder(debuggerPropertiesService, deploymentExecutor);
        calls.verify(debuggerPropertiesService).refreshRuntimePropertiesForDeployment();
        calls.verify(deploymentExecutor).execute(any());
    }

    @Test
    void skipsRuntimeSettingsRefreshWhenNoDeploymentsAreUpdated() throws Exception {
        service.processAndUpdateState(DeploymentsUpdate.builder().build(), false);

        verifyNoInteractions(debuggerPropertiesService);
    }

    @Test
    void reportsACompletedChainWhileAnotherChainIsStillStopping() throws Exception {
        CountDownLatch slowStopStarted = new CountDownLatch(1);
        CountDownLatch allowSlowStopToFinish = new CountDownLatch(1);
        CountDownLatch stateReported = new CountDownLatch(1);
        doAnswer(invocation -> {
            DeploymentInfo deploymentInfo = invocation.getArgument(1);
            if ("slow".equals(deploymentInfo.getChainId())) {
                slowStopStarted.countDown();
                allowSlowStopToFinish.await();
            }
            return null;
        }).when(deploymentProcessingService).processStopContext(
                isNull(), any(DeploymentInfo.class), isNull());
        doAnswer(invocation -> {
            stateReported.countDown();
            return null;
        }).when(engineStateReporter).addStateToQueue(any());
        doAnswer(invocation -> {
            new Thread(invocation.getArgument(0, Runnable.class)).start();
            return null;
        }).when(deploymentExecutor).execute(any());

        DeploymentUpdate fastStop = DeploymentUpdate.builder()
                .deploymentInfo(DeploymentInfo.builder().deploymentId("fast").chainId("fast")
                        .snapshotId("fast-snapshot").build())
                .build();
        DeploymentUpdate slowStop = DeploymentUpdate.builder()
                .deploymentInfo(DeploymentInfo.builder().deploymentId("slow").chainId("slow")
                        .snapshotId("slow-snapshot").build())
                .build();
        DeploymentsUpdate update = DeploymentsUpdate.builder().stop(List.of(fastStop, slowStop)).build();
        CompletableFuture<Void> processing = CompletableFuture.runAsync(() -> {
            try {
                service.processAndUpdateState(update, false);
            } catch (Exception exception) {
                throw new RuntimeException(exception);
            }
        });

        try {
            assertTrue(slowStopStarted.await(5, TimeUnit.SECONDS));
            assertTrue(stateReported.await(5, TimeUnit.SECONDS));
            assertFalse(processing.isDone());
        } finally {
            allowSlowStopToFinish.countDown();
        }
        processing.get(5, TimeUnit.SECONDS);
    }

    @Test
    void rejectsDeploymentWhenNestedGroovyScriptCannotCompile() throws Exception {
        when(groovyShellFactory.createGroovyShell(null)).thenReturn(new GroovyShell());
        RoutesDefinition routesDefinition = routesWithNestedGroovyScript("if (");
        Method method = IntegrationRuntimeService.class.getDeclaredMethod("compileGroovyScripts",
                RoutesDefinition.class, GroovyLanguageWithResettableCache.class);
        method.setAccessible(true);

        InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                () -> method.invoke(service, routesDefinition, new GroovyLanguageWithResettableCache()));

        assertSame(RuntimeException.class, thrown.getCause().getClass());
    }

    @Test
    void compilesValidNestedGroovyScriptBeforeDeployment() throws Exception {
        when(groovyShellFactory.createGroovyShell(null)).thenReturn(new GroovyShell());
        Method method = IntegrationRuntimeService.class.getDeclaredMethod("compileGroovyScripts",
                RoutesDefinition.class, GroovyLanguageWithResettableCache.class);
        method.setAccessible(true);

        assertDoesNotThrow(() -> method.invoke(service, routesWithNestedGroovyScript("return null"),
                new GroovyLanguageWithResettableCache()));

        verify(groovyShellFactory).createGroovyShell(null);
    }

    @Test
    void deploysWhitespaceOnlyGroovyScriptAndPreservesBody() throws Exception {
        when(groovyShellFactory.createGroovyShell(null)).thenReturn(new GroovyShell());
        RoutesDefinition routes = new RoutesDefinition();
        RouteDefinition route = new RouteDefinition();
        route.from("direct:empty-script");
        route.getOutputs().add(new ScriptDefinition(new GroovyExpression("   ")));
        routes.getRoutes().add(route);
        Method method = IntegrationRuntimeService.class.getDeclaredMethod("compileGroovyScripts",
                RoutesDefinition.class, GroovyLanguageWithResettableCache.class);
        method.setAccessible(true);
        try (DefaultCamelContext context = new DefaultCamelContext()) {
            method.invoke(service, routes, GroovyLanguageWithResettableCache.bindTo(context));
            context.addRouteDefinitions(routes.getRoutes());
            context.start();
            assertEquals("body", context.createProducerTemplate().requestBody("direct:empty-script", "body"));
        }
    }

    private static RoutesDefinition routesWithNestedGroovyScript(String script) {
        RouteDefinition routeDefinition = new RouteDefinition();
        ChoiceDefinition choice = new ChoiceDefinition();
        WhenDefinition when = new WhenDefinition(new SimpleExpression("true"));
        when.getOutputs().add(new ScriptDefinition(new GroovyExpression(script)));
        choice.addOutput(when);
        routeDefinition.getOutputs().add(choice);

        RoutesDefinition routesDefinition = new RoutesDefinition();
        routesDefinition.getRoutes().add(routeDefinition);
        return routesDefinition;
    }

    @Test
    void stopsTheContextEvenWhenAStopActionThrowsAndRethrowsAfterward() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        when(context.isRunning()).thenReturn(true);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();
        RuntimeException failure = new RuntimeException("route removal failed");
        doThrow(failure).when(deploymentProcessingService).processStopContext(context, deploymentInfo, null);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.stopDeploymentContext(context, deploymentInfo));

        assertSame(failure, thrown);
        verify(quartzSchedulerService).removeSchedulerJobsFromContexts(List.of(context));
        verify(context).stop();
    }

    @Test
    void stopsARunningContextWhenStopActionsSucceed() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        when(context.isRunning()).thenReturn(true);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();

        assertDoesNotThrow(() -> service.stopDeploymentContext(context, deploymentInfo));

        verify(quartzSchedulerService).removeSchedulerJobsFromContexts(List.of(context));
        verify(context).stop();
    }

    @Test
    void doesNotCallStopOnAnAlreadyStoppedContext() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        when(context.isRunning()).thenReturn(false);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();

        assertDoesNotThrow(() -> service.stopDeploymentContext(context, deploymentInfo));

        verify(context, never()).stop();
    }

    @Test
    void doesNothingWithANullContextWhenStopActionsSucceed() {
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();

        assertDoesNotThrow(() -> service.stopDeploymentContext(null, deploymentInfo));

        verify(quartzSchedulerService, never()).removeSchedulerJobsFromContexts(any());
    }

    @Test
    void rethrowsWithoutTouchingSchedulerOrContextWhenContextIsNull() {
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();
        RuntimeException failure = new RuntimeException("route removal failed");
        doThrow(failure).when(deploymentProcessingService).processStopContext(null, deploymentInfo, null);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.stopDeploymentContext(null, deploymentInfo));

        assertSame(failure, thrown);
        verify(quartzSchedulerService, never()).removeSchedulerJobsFromContexts(any());
    }

    @Test
    void attachesStopFailureAsSuppressedAndDoesNotReplaceTheOriginalStartFailure() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();
        DeploymentConfiguration configuration = DeploymentConfiguration.builder().build();
        Exception startFailure = new RuntimeException("bad xml");
        RuntimeException stopFailure = new RuntimeException("route removal failed");
        doThrow(stopFailure).when(deploymentProcessingService)
                .processStopContext(context, deploymentInfo, configuration);

        service.attachStopFailureToStartFailure(startFailure, context, deploymentInfo, configuration);

        assertEquals(1, startFailure.getSuppressed().length);
        assertSame(stopFailure, startFailure.getSuppressed()[0]);
        verify(quartzSchedulerService).commitScheduledJobs();
    }

    @Test
    void doesNotAddASuppressedExceptionWhenStopActionsSucceed() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("d1").chainId("c1").build();
        DeploymentConfiguration configuration = DeploymentConfiguration.builder().build();
        Exception startFailure = new RuntimeException("bad xml");

        service.attachStopFailureToStartFailure(startFailure, context, deploymentInfo, configuration);

        assertEquals(0, startFailure.getSuppressed().length);
        verify(quartzSchedulerService).commitScheduledJobs();
        verify(deploymentProcessingService).processStopContext(context, deploymentInfo, configuration);
    }

    @Test
    void stopSupersededContextLogsAndDoesNotThrowWhenRouteRegistrationExceptionOccurs() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        when(context.isRunning()).thenReturn(true);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("old").chainId("c1").build();
        doThrow(new RouteRegistrationException("route removal failed"))
                .when(deploymentProcessingService).processStopContext(context, deploymentInfo, null);

        // The error log formats an ErrorCode, which needs the prefix that PropertiesConfiguration
        // sets during Spring startup. No context boots in this test, so stub the prefix instead of
        // relying on another test class in the same JVM to have set it.
        try (MockedStatic<ErrorCodePrefix> errorCodePrefix = mockStatic(ErrorCodePrefix.class)) {
            errorCodePrefix.when(ErrorCodePrefix::getCodePrefix).thenReturn("cip");

            assertDoesNotThrow(() -> service.stopSupersededContext(context, deploymentInfo));
        }

        verify(context).stop();
    }

    @Test
    void stopSupersededContextRethrowsOtherRuntimeExceptions() {
        SpringCamelContext context = mock(SpringCamelContext.class);
        DeploymentInfo deploymentInfo = DeploymentInfo.builder().deploymentId("old").chainId("c1").build();
        RuntimeException unexpected = new IllegalStateException("boom");
        doThrow(unexpected).when(deploymentProcessingService).processStopContext(context, deploymentInfo, null);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> service.stopSupersededContext(context, deploymentInfo));

        assertSame(unexpected, thrown);
    }
}
