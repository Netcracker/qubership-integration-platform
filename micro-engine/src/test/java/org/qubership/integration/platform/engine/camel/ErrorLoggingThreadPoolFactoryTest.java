package org.qubership.integration.platform.engine.camel;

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
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class ErrorLoggingThreadPoolFactoryTest {

    private final ErrorLoggingThreadPoolFactory factory = new ErrorLoggingThreadPoolFactory();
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

    @Test
    void shouldPreserveSubmittedFailureForFutureGet() {
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, Thread::new));
        IllegalStateException failure = new IllegalStateException("Task failed");

        Future<?> future = executor.submit(() -> {
            throw failure;
        });

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> future.get(2, TimeUnit.SECONDS));
        assertSame(failure, thrown.getCause());
    }

    @Test
    void shouldLogErrorWhenSubmittedTaskThrowsVirtualMachineError() throws Exception {
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "wiretap-worker")));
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "async-worker")));
        IllegalStateException failure = new IllegalStateException("branch failure");

        executor.submit(() -> {
            throw failure;
        });

        assertSame(failure, awaitNextErrorRecord().getThrown());
    }

    @Test
    void shouldLogErrorWhenExecutedRunnableThrowsError() throws Exception {
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "exec-worker")));
        AssertionError failure = new AssertionError("execute failure");

        executor.execute(() -> {
            throw failure;
        });

        assertSame(failure, awaitNextErrorRecord().getThrown());
    }

    @Test
    void shouldLogErrorWhenCallerRunsPolicyExecutesFailingTaskInline() throws Exception {
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 0, false,
                new ThreadPoolExecutor.CallerRunsPolicy(),
                runnable -> new Thread(runnable, "saturated-worker")));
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 0, false,
                null,
                runnable -> new Thread(runnable, "saturated-exec-worker")));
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 0, false,
                ThreadPoolRejectedPolicy.CallerRuns.asRejectedExecutionHandler(),
                runnable -> new Thread(runnable, "camel-caller-runs-worker")));
        ThreadPoolExecutor pool = assertInstanceOf(ThreadPoolExecutor.class, executor);
        assertInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class, pool.getRejectedExecutionHandler());
        assertEquals("CallerRuns", pool.getRejectedExecutionHandler().toString());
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 0, false, null, Thread::new));
        executor.shutdown();

        executor.execute(() -> {
            throw new IllegalStateException("must not run after shutdown");
        });

        assertEquals(0, errorRecords.size());
    }

    @Test
    void shouldPreserveCustomRejectedExecutionHandler() {
        ThreadPoolExecutor.AbortPolicy customHandler = new ThreadPoolExecutor.AbortPolicy();
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 0, false, customHandler, Thread::new));
        ThreadPoolExecutor pool = assertInstanceOf(ThreadPoolExecutor.class, executor);

        assertSame(customHandler, pool.getRejectedExecutionHandler());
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "ok-worker")));

        executor.submit(() -> { }).get(2, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));

        assertEquals(0, errorRecords.size());
    }

    @Test
    void shouldNotLogErrorWhenSubmittedTaskIsCancelled() throws Exception {
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "cancel-worker")));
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
        ExecutorService executor = track(factory.newThreadPool(
                1, 1, 60L, TimeUnit.SECONDS, 10, false, null, runnable -> new Thread(runnable, "interrupt-worker")));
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

    @Test
    void shouldRejectNegativeCorePoolSize() {
        assertThrows(IllegalArgumentException.class, () -> factory.newThreadPool(
                -1, 1, 60L, TimeUnit.SECONDS, 10, false, null, Thread::new));
    }

    @Test
    void shouldRejectMaxPoolSizeSmallerThanCorePoolSize() {
        assertThrows(IllegalArgumentException.class, () -> factory.newThreadPool(
                2, 1, 60L, TimeUnit.SECONDS, 10, false, null, Thread::new));
    }

    @Test
    void shouldNormalizeZeroCorePoolSizeWithNonPositiveQueue() {
        ExecutorService synchronousZeroCore = track(factory.newThreadPool(
                0, 0, 60L, TimeUnit.SECONDS, 0, true, null, Thread::new));
        ThreadPoolExecutor pool = assertInstanceOf(ThreadPoolExecutor.class, synchronousZeroCore);
        assertEquals(1, pool.getCorePoolSize());
        assertEquals(1, pool.getMaximumPoolSize());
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
