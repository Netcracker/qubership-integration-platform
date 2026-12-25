package org.qubership.integration.platform.engine.camel;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ExtendedCamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.component.file.GenericFile;
import org.apache.camel.component.file.GenericFileOperationFailedException;
import org.apache.camel.component.file.remote.SftpConsumer;
import org.apache.camel.component.file.remote.SftpEndpoint;
import org.apache.camel.component.file.remote.SftpRemoteFile;
import org.apache.camel.component.google.pubsub.GooglePubsubComponent;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.observation.MicrometerObservationTracer;
import org.apache.camel.spi.ComponentCustomizer;
import org.apache.camel.spi.ExceptionHandler;
import org.apache.camel.support.processor.idempotent.MemoryIdempotentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.camel.components.grpc.GrpcCustomComponent;
import org.qubership.integration.platform.engine.camel.components.pubsub.CustomGooglePubSubComponent;
import org.qubership.integration.platform.engine.camel.context.propagation.ChannelRequestIdSendInterceptor;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class ContextCustomizerTest {

    @Mock
    private MicrometerObservationTracer tracer;

    @Mock
    private CamelDebugger debugger;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private CamelContext camelContext;

    @Mock
    private ExtendedCamelContext camelContextExtension;

    private ContextCustomizer contextCustomizer;

    @BeforeEach
    void setUp() {
        contextCustomizer = new ContextCustomizer();
        contextCustomizer.tracer = tracer;
        contextCustomizer.debugger = debugger;
        lenient().when(camelContext.getCamelContextExtension()).thenReturn(camelContextExtension);
    }

    @Test
    void shouldInitializeTracerAndConfigureDebugger() {
        contextCustomizer.configure(camelContext);

        InOrder inOrder = inOrder(tracer, camelContext);
        inOrder.verify(tracer).init(camelContext);
        inOrder.verify(camelContext).setDebugger(debugger);
        inOrder.verify(camelContext).setDebugging(true);
    }

    @Test
    void shouldRegisterTheGrpcComponentThatResolvesStubsThroughTheChain() {
        contextCustomizer.configure(camelContext);

        verify(camelContext).addComponent(eq("grpc"), isA(GrpcCustomComponent.class));
    }

    @Test
    void shouldInstallQipCircuitBreakerProcessorFactoryBeforeRoutesStart() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            contextCustomizer.configure(context);

            context.start();

            assertInstanceOf(CustomCircuitBreakerProcessorFactory.class,
                    org.apache.camel.support.PluginHelper.getProcessorFactory(context));
        }
    }

    @Test
    void shouldInstallQipCircuitBreakerProcessorFactoryWhenContextIsCustomized() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            contextCustomizer.configure(context);

            assertInstanceOf(CustomCircuitBreakerProcessorFactory.class,
                    org.apache.camel.support.PluginHelper.getProcessorFactory(context));
        }
    }

    @Test
    void shouldRegisterChannelRequestIdSendInterceptor() {
        contextCustomizer.configure(camelContext);

        verify(camelContext.getCamelContextExtension()).addInterceptStrategy(isA(ChannelRequestIdSendInterceptor.class));
    }

    @Test
    void shouldStartRouteWithEmptyStepAfterConfigure() throws Exception {
        contextCustomizer.configure(camelContext);

        try (CamelContext context = new DefaultCamelContext()) {
            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:start").step("empty-step").end();
                }
            });

            assertDoesNotThrow(context::start);
        }
    }

    @Test
    void shouldRegisterThePubSubComponentThatComponentCustomizersConfigure() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            // As PubSubComponentCustomizerProducer points the component at an emulator.
            ComponentCustomizer customizer = ComponentCustomizer.builder(GooglePubsubComponent.class)
                    .build(component -> component.setEndpoint("pubsub-emulator:8085"));
            context.getRegistry().bind("pubSubComponentCustomizer", customizer);

            contextCustomizer.configure(context);

            // hasComponent reads the components already added and resolves no service file.
            CustomGooglePubSubComponent component =
                    assertInstanceOf(CustomGooglePubSubComponent.class, context.hasComponent("google-pubsub"));
            assertEquals("pubsub-emulator:8085", component.getEndpoint());
        }
    }

    @Test
    void shouldReleaseSftpKeyWhenFileRetrievalFailsAfterConfigure() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            contextCustomizer.configure(context);
            SftpEndpoint endpoint = context.getEndpoint(
                    "sftp://localhost/upload?autoCreate=false&idempotent=true&initialDelay=60000",
                    SftpEndpoint.class);
            MemoryIdempotentRepository repository = new MemoryIdempotentRepository();
            ExceptionHandler exceptionHandler = mock(ExceptionHandler.class);
            endpoint.setIdempotentRepository(repository);
            endpoint.setExceptionHandler(exceptionHandler);
            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from(endpoint).routeId("sftp-recovery").process(exchange -> { });
                }
            });
            context.start();
            SftpConsumer consumer = (SftpConsumer) context.getRoute("sftp-recovery").getConsumer();
            GenericFile<SftpRemoteFile> file = new GenericFile<>();
            file.setAbsoluteFilePath("upload/report.txt");
            file.setFileName("report.txt");
            file.setFileNameOnly("report.txt");
            file.setEndpointPath("upload");
            file.setRelativeFilePath("report.txt");
            Exchange exchange = endpoint.createExchange(file);
            repository.add(file.getAbsoluteFilePath());
            GenericFileOperationFailedException failure =
                    new GenericFileOperationFailedException("Cannot retrieve file: upload/report.txt");

            consumer.getExceptionHandler().handleException("Download failed", exchange, failure);

            assertFalse(repository.contains(file.getAbsoluteFilePath()));
            verify(exceptionHandler).handleException("Download failed", exchange, failure);
        }
    }

    @Test
    void shouldPropagateExceptionWhenTracerInitializationFails() {
        RuntimeException exception = new RuntimeException("Failed to initialize tracer");

        doThrow(exception).when(tracer).init(camelContext);

        RuntimeException result = assertThrows(RuntimeException.class, () -> contextCustomizer.configure(camelContext));

        assertSame(exception, result);
        verifyNoInteractions(debugger);
        verify(camelContext, org.mockito.Mockito.never()).setDebugger(debugger);
        verify(camelContext, org.mockito.Mockito.never()).setDebugging(true);
    }

    @Test
    void shouldPropagateExceptionWhenDebuggerSetupFails() {
        RuntimeException exception = new RuntimeException("Failed to set debugger");

        doThrow(exception).when(camelContext).setDebugger(debugger);

        RuntimeException result = assertThrows(RuntimeException.class, () -> contextCustomizer.configure(camelContext));

        assertSame(exception, result);
        verify(tracer).init(camelContext);
        verify(camelContext, org.mockito.Mockito.never()).setDebugging(true);
    }

    @Test
    void shouldPropagateCurrentContextWhenReusingAWorker() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            contextCustomizer.configure(context);
            context.setDebugging(false);
            context.start();
            var pool = context.getExecutorServiceManager().newFixedThreadPool(this, "worker", 1);
            ContextKey<String> key = ContextKey.named("request");
            try (Scope ignored = Context.current().with(key, "first").makeCurrent()) {
                pool.submit(() -> { }).get(5, TimeUnit.SECONDS);
            }

            try (Scope ignored = Context.current().with(key, "second").makeCurrent()) {
                assertEquals("second", pool.submit(() -> Context.current().get(key)).get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void shouldLogUncaughtVirtualMachineErrorFromWireTapAsyncBranch() throws Exception {
        List<LogRecord> errorRecords = new CopyOnWriteArrayList<>();
        CountDownLatch errorLogged = new CountDownLatch(1);
        Logger rootLogger = Logger.getLogger("");
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                if (logRecord.getLevel().intValue() >= Level.SEVERE.intValue()
                        && logRecord.getThrown() instanceof VirtualMachineError) {
                    errorRecords.add(logRecord);
                    errorLogged.countDown();
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        rootLogger.addHandler(handler);
        try (CamelContext context = new DefaultCamelContext()) {
            contextCustomizer.configure(context);
            context.setDebugging(false);
            context.getShutdownStrategy().setTimeout(1);
            VirtualMachineError codeCacheError = new VirtualMachineError("Out of space in CodeCache for adapters") { };
            context.addRoutes(new RouteBuilder() {
                @Override
                public void configure() {
                    from("direct:start")
                            .wireTap("direct:async-branch")
                            .setBody(constant("ok"));
                    from("direct:async-branch")
                            .process(exchange -> {
                                throw codeCacheError;
                            });
                }
            });
            context.start();

            String response = context.createProducerTemplate().requestBody("direct:start", "input", String.class);

            assertEquals("ok", response);
            assertTrue(errorLogged.await(2, TimeUnit.SECONDS), "Timed out waiting for VirtualMachineError log record");
            assertEquals(1, errorRecords.size());
            assertSame(codeCacheError, errorRecords.getFirst().getThrown());
        } finally {
            rootLogger.removeHandler(handler);
        }
    }
}
