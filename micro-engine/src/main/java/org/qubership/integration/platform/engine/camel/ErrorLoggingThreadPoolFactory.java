package org.qubership.integration.platform.engine.camel;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.spi.ExecutorServiceManager;
import org.apache.camel.spi.ThreadPoolFactory;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.util.concurrent.Rejectable;
import org.apache.camel.util.concurrent.RejectableFutureTask;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Logs task failures even when the caller handles the exception through
 * {@link java.util.concurrent.Future#get()}. The installed Camel provider still creates each pool.
 */
@Slf4j
@RequiredArgsConstructor
public class ErrorLoggingThreadPoolFactory implements ThreadPoolFactory {
    private final ThreadPoolFactory delegate;

    public static void install(ExecutorServiceManager manager) {
        manager.setThreadPoolFactory(new ErrorLoggingThreadPoolFactory(manager.getThreadPoolFactory()));
    }

    @Override
    public ExecutorService newCachedThreadPool(ThreadFactory threadFactory) {
        return new LoggingExecutor(delegate.newCachedThreadPool(threadFactory));
    }

    @Override
    public ExecutorService newThreadPool(ThreadPoolProfile profile, ThreadFactory threadFactory) {
        return new LoggingExecutor(delegate.newThreadPool(profile, threadFactory));
    }

    @Override
    public ScheduledExecutorService newScheduledThreadPool(ThreadPoolProfile profile, ThreadFactory threadFactory) {
        return delegate.newScheduledThreadPool(profile, threadFactory);
    }

    private static void logFailure(Throwable failure) {
        log.error("Uncaught failure in Camel async task on thread '{}'",
                Thread.currentThread().getName(), failure);
    }

    @RequiredArgsConstructor
    private static class LoggingRunnable implements Runnable {
        private final Runnable task;

        @Override
        public void run() {
            try {
                task.run();
            } catch (Throwable failure) {
                logFailure(failure);
                throw failure;
            }
        }
    }

    private static final class LoggingRejectable extends LoggingRunnable implements Rejectable {
        private final Rejectable rejectable;

        private LoggingRejectable(Runnable task, Rejectable rejectable) {
            super(task);
            this.rejectable = rejectable;
        }

        @Override
        public void reject() {
            rejectable.reject();
        }
    }

    @RequiredArgsConstructor
    private static final class LoggingExecutor extends AbstractExecutorService {
        private final ExecutorService executor;

        @Override
        public void execute(Runnable task) {
            Objects.requireNonNull(task);
            if (task instanceof LoggingFutureTask<?> || task instanceof LoggingRejectableFutureTask<?>) {
                executor.execute(task);
            } else if (task instanceof Rejectable rejectable) {
                executor.execute(new LoggingRejectable(task, rejectable));
            } else {
                executor.execute(new LoggingRunnable(task));
            }
        }

        @Override
        public void shutdown() {
            executor.shutdown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            return executor.shutdownNow().stream()
                    .map(task -> task instanceof LoggingRunnable wrapped ? wrapped.task : task)
                    .toList();
        }

        @Override
        public boolean isShutdown() {
            return executor.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return executor.isTerminated();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            return executor.awaitTermination(timeout, unit);
        }

        @Override
        protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
            if (runnable instanceof Rejectable) {
                return new LoggingRejectableFutureTask<>(runnable, value);
            }
            return new LoggingFutureTask<>(runnable, value);
        }

        @Override
        protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
            if (callable instanceof Rejectable) {
                return new LoggingRejectableFutureTask<>(callable);
            }
            return new LoggingFutureTask<>(callable);
        }
    }

    private static final class LoggingFutureTask<V> extends FutureTask<V> {

        private LoggingFutureTask(Runnable runnable, V result) {
            super(runnable, result);
        }

        private LoggingFutureTask(Callable<V> callable) {
            super(callable);
        }

        @Override
        protected void setException(Throwable t) {
            super.setException(t);
            if (!isCancelled()) {
                logFailure(t);
            }
        }
    }

    private static final class LoggingRejectableFutureTask<V> extends RejectableFutureTask<V> {

        private LoggingRejectableFutureTask(Runnable runnable, V result) {
            super(runnable, result);
        }

        private LoggingRejectableFutureTask(Callable<V> callable) {
            super(callable);
        }

        @Override
        protected void setException(Throwable t) {
            super.setException(t);
            if (!isCancelled()) {
                logFailure(t);
            }
        }
    }
}
