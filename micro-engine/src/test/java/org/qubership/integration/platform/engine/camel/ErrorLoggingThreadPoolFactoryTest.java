package org.qubership.integration.platform.engine.camel;

import org.apache.camel.spi.ThreadPoolFactory;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.support.DefaultThreadPoolFactory;
import org.apache.camel.util.concurrent.Rejectable;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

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
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class ErrorLoggingThreadPoolFactoryTest {

    private final ErrorLoggingThreadPoolFactory factory =
            new ErrorLoggingThreadPoolFactory(new DefaultThreadPoolFactory());
    private final List<ExecutorService> executors = new ArrayList<>();
    private final BlockingQueue<LogRecord> errorRecords = new LinkedBlockingQueue<>();
    private Logger factoryLogger;
    private Handler logHandler;

    @BeforeEach
    void setUp() {
        factoryLogger = Logger.getLogger(ErrorLoggingThreadPoolFactory.class.getName());
        logHandler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                if (logRecord.getLevel().intValue() >= Level.SEVERE.intValue()) {
                    errorRecords.add(logRecord);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        factoryLogger.addHandler(logHandler);
    }

    @AfterEach
    void tearDown() {
        executors.forEach(ExecutorService::shutdownNow);
        factoryLogger.removeHandler(logHandler);
        errorRecords.clear();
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
    void shouldLogErrorWhenSubmittedTaskThrowsVirtualMachineError() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "wiretap-worker"));
        VirtualMachineError failure = new VirtualMachineError("Out of space in CodeCache for adapters") { };

        executor.submit(() -> {
            throw failure;
        });

        LogRecord logRecord = awaitNextErrorRecord();
        assertSame(failure, logRecord.getThrown());
        assertEquals("Uncaught failure in Camel async task on thread 'wiretap-worker'", logRecord.getMessage());
    }

    @Test
    void shouldLogErrorWhenSubmittedTaskThrowsRuntimeException() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "async-worker"));
        IllegalStateException failure = new IllegalStateException("branch failure");

        executor.submit(() -> {
            throw failure;
        });

        assertSame(failure, awaitNextErrorRecord().getThrown());
    }

    @Test
    void shouldLogErrorWhenExecutedRunnableThrowsError() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "exec-worker"));
        AssertionError failure = new AssertionError("execute failure");

        executor.execute(() -> {
            throw failure;
        });

        assertSame(failure, awaitNextErrorRecord().getThrown());
    }

    @Test
    void shouldLogErrorWhenCallerRunsPolicyExecutesFailingTaskInline() throws Exception {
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

        VirtualMachineError failure = new VirtualMachineError("Out of space in CodeCache for adapters") { };
        try {
            executor.submit(() -> {
                throw failure;
            });

            LogRecord logRecord = awaitNextErrorRecord();
            assertSame(failure, logRecord.getThrown());
            assertEquals(
                    "Uncaught failure in Camel async task on thread '" + Thread.currentThread().getName() + "'",
                    logRecord.getMessage());
            assertEquals(0, errorRecords.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void shouldLogErrorOnceAndPropagateThrowableWhenSaturatedExecuteRunsInline() throws Exception {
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
            LogRecord logRecord = awaitNextErrorRecord();
            assertSame(failure, logRecord.getThrown());
            assertEquals(
                    "Uncaught failure in Camel async task on thread '" + Thread.currentThread().getName() + "'",
                    logRecord.getMessage());
            assertEquals(0, errorRecords.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void shouldLogErrorOnceWhenCamelCallerRunsPolicyExecutesFailingRunnableInline() throws Exception {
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
            LogRecord logRecord = awaitNextErrorRecord();
            assertSame(failure, logRecord.getThrown());
            assertEquals(0, errorRecords.size());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void shouldNotRunOrLogRejectedTaskAfterShutdownUnderDefaultCallerRunsPolicy() {
        ExecutorService executor = newPool(0, null, Thread::new);
        executor.shutdown();

        executor.execute(() -> {
            throw new IllegalStateException("must not run after shutdown");
        });

        assertEquals(0, errorRecords.size());
    }

    @Test
    void shouldPreserveCustomRejectedExecutionHandler() {
        ThreadPoolExecutor.AbortPolicy customHandler = new ThreadPoolExecutor.AbortPolicy();
        ExecutorService executor = newPool(0, customHandler, Thread::new);
        executor.shutdown();

        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> { }));
    }

    @Test
    void shouldLogErrorWhenCachedThreadPoolTaskThrowsError() throws Exception {
        ExecutorService executor = track(
                factory.newCachedThreadPool(runnable -> new Thread(runnable, "cached-worker")));
        AssertionError failure = new AssertionError("cached task failed");

        executor.submit(() -> {
            throw failure;
        });

        assertSame(failure, awaitNextErrorRecord().getThrown());
    }

    @Test
    void shouldNotLogErrorWhenSubmittedTaskCompletesNormally() throws Exception {
        ExecutorService executor = newPool(10, null, runnable -> new Thread(runnable, "ok-worker"));

        executor.submit(() -> { }).get(2, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));

        assertEquals(0, errorRecords.size());
    }

    @Test
    void shouldNotLogErrorWhenSubmittedTaskIsCancelled() throws Exception {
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

        assertEquals(0, errorRecords.size());
    }

    @Test
    void shouldNotLogErrorWhenRunningTaskThrowsAfterCancelMayInterrupt() throws Exception {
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

        assertEquals(0, errorRecords.size());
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

    private LogRecord awaitNextErrorRecord() throws InterruptedException {
        LogRecord logRecord = errorRecords.poll(2, TimeUnit.SECONDS);
        assertNotNull(logRecord, "Timed out waiting for error log record");
        return logRecord;
    }
}
