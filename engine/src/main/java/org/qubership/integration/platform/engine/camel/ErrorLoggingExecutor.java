package org.qubership.integration.platform.engine.camel;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.util.concurrent.Rejectable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
@RequiredArgsConstructor
final class ErrorLoggingExecutor extends AbstractExecutorService {
    final ExecutorService executor;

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

    @Override
    public String toString() {
        return executor.toString();
    }

    @Override
    public void execute(Runnable task) {
        Objects.requireNonNull(task);
        if (task instanceof LoggingFutureTask<?>) {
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
        return originalTasks(executor.shutdownNow());
    }

    static List<Runnable> originalTasks(List<Runnable> tasks) {
        return tasks.stream()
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
        return taskFor(Executors.callable(runnable, value), runnable);
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
        return taskFor(callable, callable);
    }

    private static <T> RunnableFuture<T> taskFor(Callable<T> callable, Object original) {
        return original instanceof Rejectable rejectable
                ? new LoggingRejectableFutureTask<>(callable, rejectable)
                : new LoggingFutureTask<>(callable);
    }

    private static class LoggingFutureTask<V> extends FutureTask<V> {
        private LoggingFutureTask(Callable<V> callable) {
            super(callable);
        }

        @Override
        protected void setException(Throwable failure) {
            super.setException(failure);
            if (!isCancelled()) {
                logFailure(failure);
            }
        }
    }

    private static final class LoggingRejectableFutureTask<V> extends LoggingFutureTask<V> implements Rejectable {
        private final Rejectable rejectable;

        private LoggingRejectableFutureTask(Callable<V> callable, Rejectable rejectable) {
            super(callable);
            this.rejectable = rejectable;
        }

        @Override
        public void reject() {
            rejectable.reject();
        }
    }
}
