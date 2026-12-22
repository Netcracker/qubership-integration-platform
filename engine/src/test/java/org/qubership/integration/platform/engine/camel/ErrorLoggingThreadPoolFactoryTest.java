package org.qubership.integration.platform.engine.camel;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.spi.ThreadPoolFactory;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.support.DefaultThreadPoolFactory;
import org.apache.camel.util.concurrent.Rejectable;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorLoggingThreadPoolFactoryTest {

    private final ErrorLoggingThreadPoolFactory factory =
            new ErrorLoggingThreadPoolFactory(new DefaultThreadPoolFactory());
    private final List<ExecutorService> executors = new ArrayList<>();
    private final BlockingQueue<ILoggingEvent> events = new LinkedBlockingQueue<>();
    private Logger factoryLogger;
    private AppenderBase<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        factoryLogger = (Logger) LoggerFactory.getLogger(ErrorLoggingThreadPoolFactory.class);
        appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent eventObject) {
                events.add(eventObject);
            }
        };
        appender.start();
        factoryLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        executors.forEach(ExecutorService::shutdownNow);
        factoryLogger.detachAppender(appender);
        appender.stop();
        events.clear();
    }

    private interface RejectableTask extends Runnable, Rejectable {
    }

    @Test
    void shouldForwardRejectionOfExecutedTask() {
        ExecutorService executor = newPool(0, (task, pool) -> ((Rejectable) task).reject(), Thread::new);
        executor.shutdown();
        RejectableTask task = mock(RejectableTask.class);

        executor.execute(task);

        verify(task).reject();
    }

    @Test
    void shouldForwardRejectionOfSubmittedTask() {
        ExecutorService executor = newPool(0, (task, pool) -> ((Rejectable) task).reject(), Thread::new);
        executor.shutdown();
        RejectableTask task = mock(RejectableTask.class);

        executor.submit(task);

        verify(task).reject();
    }

    @Test
    void shouldKeepPerTaskExecutionFromTheInstalledProvider() throws Exception {
        ThreadPoolFactory provider = mock(ThreadPoolFactory.class);
        ThreadPoolProfile profile = new ThreadPoolProfile("virtual");
        ThreadFactory threads = Thread.ofVirtual().factory();
        ExecutorService perTask = track(Executors.newThreadPerTaskExecutor(threads));
        when(provider.newThreadPool(profile, threads)).thenReturn(perTask);

        var decorated = new ErrorLoggingThreadPoolFactory(provider).newThreadPool(profile, threads);
        Thread first = decorated.submit(Thread::currentThread).get(2, TimeUnit.SECONDS);
        Thread second = decorated.submit(Thread::currentThread).get(2, TimeUnit.SECONDS);

        assertTrue(first.isVirtual());
        assertNotSame(first, second);
    }

    @Test
    void shouldLeaveScheduledExecutorWithTheInstalledProvider() {
        ThreadPoolFactory provider = mock(ThreadPoolFactory.class);
        ThreadPoolProfile profile = new ThreadPoolProfile("scheduled");
        ThreadFactory threads = Executors.defaultThreadFactory();
        ScheduledExecutorService scheduled = mock(ScheduledExecutorService.class);
        when(provider.newScheduledThreadPool(profile, threads)).thenReturn(scheduled);

        assertSame(scheduled, new ErrorLoggingThreadPoolFactory(provider).newScheduledThreadPool(profile, threads));
    }

    @Test
    void shouldPreserveSubmittedFailureForFutureGet() {
        ExecutorService executor = newPool(10, null, Thread::new);
        IllegalStateException failure = new IllegalStateException("Task failed");

        Future<?> future = executor.submit(() -> {
            throw failure;
        });

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> future.get(2, TimeUnit.SECONDS));
        assertSame(failure, thrown.getCause());
    }

    @Test
    void logsErrorWhenSubmittedTaskThrowsVirtualMachineError() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "wiretap-worker"));
        VirtualMachineError failure = new VirtualMachineError("Out of space in CodeCache for adapters") { };

        executor.submit(() -> {
            throw failure;
        });

        ILoggingEvent event = awaitNextEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals("Uncaught failure in Camel async task on thread 'wiretap-worker'", event.getFormattedMessage());
        assertEquals(failure.getMessage(), event.getThrowableProxy().getMessage());
    }

    @Test
    void logsErrorWhenSubmittedTaskThrowsRuntimeException() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "async-worker"));

        executor.submit(() -> {
            throw new IllegalStateException("branch failure");
        });

        ILoggingEvent event = awaitNextEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals("branch failure", event.getThrowableProxy().getMessage());
    }

    @Test
    void logsErrorWhenExecutedRunnableThrowsError() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "exec-worker"));

        executor.execute(() -> {
            throw new AssertionError("execute failure");
        });

        ILoggingEvent event = awaitNextEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals("execute failure", event.getThrowableProxy().getMessage());
    }

    @Test
    void logsErrorWhenCallerRunsPolicyExecutesFailingTaskInline() throws Exception {
        ExecutorService executor = newPool(0, new ThreadPoolExecutor.CallerRunsPolicy(),
                runnable -> new Thread(runnable, "saturated-worker"));
        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);

        executor.submit(() -> {
            workerBusy.countDown();
            try {
                releaseWorker.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(workerBusy.await(2, TimeUnit.SECONDS));

        try {
            executor.submit(() -> {
                throw new VirtualMachineError("Out of space in CodeCache for adapters") { };
            });

            ILoggingEvent event = awaitNextEvent();
            assertEquals(Level.ERROR, event.getLevel());
            assertEquals(
                    "Uncaught failure in Camel async task on thread '" + Thread.currentThread().getName() + "'",
                    event.getFormattedMessage());
            assertEquals("Out of space in CodeCache for adapters", event.getThrowableProxy().getMessage());
            assertEquals(0, events.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void logsErrorOnceAndPropagatesThrowableWhenSaturatedExecuteRunsInline() throws Exception {
        ExecutorService executor = newPool(0, null,
                runnable -> new Thread(runnable, "saturated-exec-worker"));
        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);

        executor.submit(() -> {
            workerBusy.countDown();
            try {
                releaseWorker.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(workerBusy.await(2, TimeUnit.SECONDS));

        VirtualMachineError failure = new VirtualMachineError("Out of space in CodeCache for adapters") { };
        try {
            VirtualMachineError thrown = assertThrows(VirtualMachineError.class, () -> executor.execute(() -> {
                throw failure;
            }));

            assertSame(failure, thrown);
            ILoggingEvent event = awaitNextEvent();
            assertEquals(Level.ERROR, event.getLevel());
            assertEquals(
                    "Uncaught failure in Camel async task on thread '" + Thread.currentThread().getName() + "'",
                    event.getFormattedMessage());
            assertEquals(failure.getMessage(), event.getThrowableProxy().getMessage());
            assertEquals(0, events.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void logsErrorOnceWhenCamelCallerRunsPolicyExecutesFailingRunnableInline() throws Exception {
        ExecutorService executor = newPool(0, ThreadPoolRejectedPolicy.CallerRuns.asRejectedExecutionHandler(),
                runnable -> new Thread(runnable, "camel-caller-runs-worker"));
        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);

        executor.submit(() -> {
            workerBusy.countDown();
            try {
                releaseWorker.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(workerBusy.await(2, TimeUnit.SECONDS));

        IllegalStateException failure = new IllegalStateException("inline execute failure");
        try {
            IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> executor.execute(() -> {
                throw failure;
            }));

            assertSame(failure, thrown);
            ILoggingEvent event = awaitNextEvent();
            assertEquals(Level.ERROR, event.getLevel());
            assertEquals(failure.getMessage(), event.getThrowableProxy().getMessage());
            assertEquals(0, events.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void doesNotRunOrLogRejectedTaskAfterShutdownUnderDefaultCallerRunsPolicy() {
        ExecutorService executor = newPool(0, null, Thread::new);
        executor.shutdown();

        executor.execute(() -> {
            throw new IllegalStateException("must not run after shutdown");
        });

        assertEquals(0, events.size());
    }

    @Test
    void preservesCustomRejectedExecutionHandler() {
        ThreadPoolExecutor.AbortPolicy customHandler = new ThreadPoolExecutor.AbortPolicy();
        ExecutorService executor = newPool(0, customHandler, Thread::new);
        executor.shutdown();

        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> { }));
    }

    @Test
    void logsErrorWhenCachedThreadPoolTaskThrowsError() throws Exception {
        ExecutorService executor = track(
                factory.newCachedThreadPool(runnable -> new Thread(runnable, "cached-worker")));

        executor.submit(() -> {
            throw new AssertionError("cached task failed");
        });

        ILoggingEvent event = awaitNextEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals("cached task failed", event.getThrowableProxy().getMessage());
    }

    @Test
    void doesNotLogErrorWhenSubmittedTaskCompletesNormally() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "ok-worker"));

        executor.submit(() -> { }).get(2, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));

        assertEquals(0, events.size());
    }

    @Test
    void doesNotLogErrorWhenSubmittedTaskIsCancelled() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "cancel-worker"));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Future<?> blockingTask = executor.submit(() -> {
            started.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        Future<?> queuedTask = executor.submit(() -> { });
        assertTrue(queuedTask.cancel(false));

        release.countDown();
        blockingTask.get(2, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));

        assertEquals(0, events.size());
    }

    @Test
    void doesNotLogErrorWhenRunningTaskThrowsAfterCancelMayInterrupt() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "interrupt-worker"));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        Future<?> runningTask = executor.submit(() -> {
            started.countDown();
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while cancelled", e);
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
        assertTrue(runningTask.cancel(true));

        executor.shutdown();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));

        assertEquals(0, events.size());
    }

    @Test
    void logsVirtualMachineErrorThrownInsideCamelWireTapBranch() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            ErrorLoggingThreadPoolFactory.install(context.getExecutorServiceManager());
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
            ILoggingEvent event = awaitNextEvent();
            assertEquals(Level.ERROR, event.getLevel());
            assertEquals(codeCacheError.getMessage(), event.getThrowableProxy().getMessage());
        }
    }

    private ExecutorService newPool(int queueSize, RejectedExecutionHandler handler, ThreadFactory threads) {
        ThreadPoolProfile profile = new ThreadPoolProfile("test") {
            @Override
            public RejectedExecutionHandler getRejectedExecutionHandler() {
                return handler;
            }
        };
        profile.setPoolSize(1);
        profile.setMaxPoolSize(1);
        profile.setKeepAliveTime(60L);
        profile.setTimeUnit(TimeUnit.SECONDS);
        profile.setMaxQueueSize(queueSize);
        profile.setAllowCoreThreadTimeOut(false);
        return track(factory.newThreadPool(profile, threads));
    }

    private ExecutorService track(ExecutorService executor) {
        executors.add(executor);
        return executor;
    }

    private ILoggingEvent awaitNextEvent() throws InterruptedException {
        ILoggingEvent event = events.poll(2, TimeUnit.SECONDS);
        assertNotNull(event, "Timed out waiting for error log event");
        return event;
    }
}
