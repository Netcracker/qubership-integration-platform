package org.qubership.integration.platform.engine.camel;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.impl.engine.DefaultExecutorServiceManager;
import org.apache.camel.spi.ExecutorServiceManager;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.support.DefaultThreadPoolFactory;
import org.apache.camel.support.LifecycleStrategySupport;
import org.apache.camel.util.concurrent.Rejectable;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ErrorLoggingExecutorTest {

    private final DefaultThreadPoolFactory factory = new DefaultThreadPoolFactory();
    private final CountDownLatch releaseWorker = new CountDownLatch(1);
    private final List<ExecutorService> executors = new ArrayList<>();
    private final BlockingQueue<ILoggingEvent> events = new LinkedBlockingQueue<>();
    private Logger factoryLogger;
    private AppenderBase<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        factoryLogger = (Logger) LoggerFactory.getLogger(ErrorLoggingExecutor.class);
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
        releaseWorker.countDown();
        executors.forEach(ExecutorService::shutdownNow);
        factoryLogger.detachAppender(appender);
        appender.stop();
        events.clear();
    }

    @Test
    void shouldKeepProviderLifecycleAndReportOriginalPoolsToCamel() throws Exception {
        DefaultThreadPoolFactory provider = new DefaultThreadPoolFactory();
        List<ThreadPoolExecutor> added = new ArrayList<>();
        List<ThreadPoolExecutor> removed = new ArrayList<>();
        try (CamelContext context = new DefaultCamelContext()) {
            context.getExecutorServiceManager().setThreadPoolFactory(provider);
            ErrorLoggingExecutorServiceManager.install(context);
            context.start();
            assertTrue(provider.isStarted());
            context.addLifecycleStrategy(new LifecycleStrategySupport() {
                @Override
                public void onThreadPoolAdd(CamelContext camel, ThreadPoolExecutor pool, String id,
                                            String source, String routeId, String profileId) {
                    added.add(pool);
                }

                @Override
                public void onThreadPoolRemove(CamelContext camel, ThreadPoolExecutor pool) {
                    removed.add(pool);
                }
            });
            var manager = context.getExecutorServiceManager();
            assertNull(manager.newThreadPool(this, "worker", "unknown-profile"));
            ExecutorService fixed = manager.newFixedThreadPool(this, "worker", 1);
            ExecutorService cached = manager.newCachedThreadPool(this, "cache");
            String profileId = manager.getDefaultThreadPoolProfile().getId();
            ExecutorService named = manager.newThreadPool(this, "named", profileId);
            assertEquals(3, added.size());
            assertEquals(added.getFirst().toString(), fixed.toString());
            assertEquals(42, named.submit(() -> 42).get(2, TimeUnit.SECONDS));

            manager.shutdownGraceful(fixed);
            manager.shutdownNow(cached);
            manager.shutdown(named);

            assertEquals(added, removed);
        }
        assertTrue(provider.isShutdown());
    }

    @Test
    void shouldStartAndShutDownInstalledManagerOnce() throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            ExecutorServiceManager manager = mock(ExecutorServiceManager.class,
                    delegatesTo(new DefaultExecutorServiceManager(context)));
            context.setExecutorServiceManager(manager);
            ErrorLoggingExecutorServiceManager.install(context);

            context.start();
            context.stop();

            verify(manager).init();
            verify(manager).start();
            verify(manager).stop();
            verify(manager).shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldReturnOriginalTasksOnImmediateShutdown(boolean throughManager) throws Exception {
        try (CamelContext context = new DefaultCamelContext()) {
            context.getExecutorServiceManager().setThreadPoolFactory(factory);
            ErrorLoggingExecutorServiceManager.install(context);
            context.start();
            ExecutorServiceManager manager = context.getExecutorServiceManager();
            ExecutorService pool = manager.newFixedThreadPool(this, "worker", 1);
            occupyWorker(pool);
            Runnable task = () -> { };
            pool.execute(task);
            Future<?> future = pool.submit(task);

            List<Runnable> pending = throughManager ? manager.shutdownNow(pool) : pool.shutdownNow();

            assertEquals(2, pending.size());
            assertSame(task, pending.getFirst());
            assertSame(future, pending.getLast());
        }
    }

    private void occupyWorker(ExecutorService pool) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        pool.execute(() -> {
            started.countDown();
            try {
                releaseWorker.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(2, TimeUnit.SECONDS));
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

    private interface RejectableCallable extends Callable<String>, Rejectable {
    }

    @Test
    void shouldForwardRejectionOfSubmittedCallable() {
        ExecutorService executor = newPool(0, (task, pool) -> ((Rejectable) task).reject(), Thread::new);
        executor.shutdown();
        RejectableCallable task = mock(RejectableCallable.class);

        executor.submit(task);

        verify(task).reject();
    }

    @Test
    void shouldKeepPerTaskExecutionFromTheInstalledProvider() throws Exception {
        ExecutorServiceManager manager = mock(ExecutorServiceManager.class);
        ThreadPoolProfile profile = new ThreadPoolProfile("virtual");
        ThreadFactory threads = Thread.ofVirtual().factory();
        ExecutorService perTask = track(Executors.newThreadPerTaskExecutor(threads));
        when(manager.newThreadPool(this, "worker", profile)).thenReturn(perTask);

        var decorated = new ErrorLoggingExecutorServiceManager(manager).newThreadPool(this, "worker", profile);
        Thread first = decorated.submit(Thread::currentThread).get(2, TimeUnit.SECONDS);
        Thread second = decorated.submit(Thread::currentThread).get(2, TimeUnit.SECONDS);

        assertTrue(first.isVirtual());
        assertNotSame(first, second);
    }

    @Test
    void shouldLeaveScheduledExecutorWithTheInstalledProvider() {
        ExecutorServiceManager manager = mock(ExecutorServiceManager.class);
        ThreadPoolProfile profile = new ThreadPoolProfile("scheduled");
        ScheduledExecutorService scheduled = mock(ScheduledExecutorService.class);
        when(manager.newScheduledThreadPool(this, "timer", profile)).thenReturn(scheduled);

        assertSame(scheduled, new ErrorLoggingExecutorServiceManager(manager).newScheduledThreadPool(this, "timer", profile));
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
        ExecutorService executor = saturatedPool(new ThreadPoolExecutor.CallerRunsPolicy());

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
    }

    @Test
    void logsErrorOnceAndPropagatesThrowableWhenSaturatedExecuteRunsInline() throws Exception {
        ExecutorService executor = saturatedPool(null);

        VirtualMachineError failure = new VirtualMachineError("Out of space in CodeCache for adapters") { };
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
    }

    @Test
    void logsErrorOnceWhenCamelCallerRunsPolicyExecutesFailingRunnableInline() throws Exception {
        ExecutorService executor = saturatedPool(ThreadPoolRejectedPolicy.CallerRuns.asRejectedExecutionHandler());

        IllegalStateException failure = new IllegalStateException("inline execute failure");
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> executor.execute(() -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        ILoggingEvent event = awaitNextEvent();
        assertEquals(Level.ERROR, event.getLevel());
        assertEquals(failure.getMessage(), event.getThrowableProxy().getMessage());
        assertEquals(0, events.size());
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
                new ErrorLoggingExecutor(factory.newCachedThreadPool(runnable -> new Thread(runnable, "cached-worker"))));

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
            ErrorLoggingExecutorServiceManager.install(context);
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

    private ExecutorService saturatedPool(RejectedExecutionHandler handler) throws InterruptedException {
        ExecutorService executor = newPool(0, handler, Thread::new);
        occupyWorker(executor);
        return executor;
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
        return track(new ErrorLoggingExecutor(factory.newThreadPool(profile, threads)));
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
