package org.qubership.integration.platform.engine.camel;

import lombok.extern.slf4j.Slf4j;
import org.apache.camel.support.DefaultThreadPoolFactory;
import org.apache.camel.util.concurrent.Rejectable;
import org.apache.camel.util.concurrent.RejectableFutureTask;
import org.apache.camel.util.concurrent.RejectableThreadPoolExecutor;
import org.apache.camel.util.concurrent.ThreadPoolRejectedPolicy;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Logs task failures even when the caller handles the exception through
 * {@link java.util.concurrent.Future#get()}. This includes tasks that run inline under
 * {@code CallerRunsPolicy}.
 */
@Slf4j
public class ErrorLoggingThreadPoolFactory extends DefaultThreadPoolFactory {

    @Override
    public ExecutorService newCachedThreadPool(ThreadFactory threadFactory) {
        return new LoggingRejectableThreadPoolExecutor(
                0,
                Integer.MAX_VALUE,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                threadFactory);
    }

    @Override
    public ExecutorService newThreadPool(
            int corePoolSize,
            int maxPoolSize,
            long keepAliveTime,
            TimeUnit timeUnit,
            int maxQueueSize,
            boolean allowCoreThreadTimeOut,
            RejectedExecutionHandler rejectedExecutionHandler,
            ThreadFactory threadFactory
    ) throws IllegalArgumentException {
        if (corePoolSize < 0) {
            throw new IllegalArgumentException("Core pool size must be >= 0, was: " + corePoolSize);
        }
        if (maxPoolSize < corePoolSize) {
            throw new IllegalArgumentException(
                    "Max pool size must be >= core pool size, was: " + maxPoolSize + " < " + corePoolSize);
        }

        boolean zeroCoreSync = corePoolSize == 0 && maxQueueSize <= 0;
        BlockingQueue<Runnable> workQueue = maxQueueSize <= 0
                ? new SynchronousQueue<>()
                : new LinkedBlockingQueue<>(maxQueueSize);

        ThreadPoolExecutor executor = new LoggingRejectableThreadPoolExecutor(
                zeroCoreSync ? 1 : corePoolSize,
                zeroCoreSync ? 1 : maxPoolSize,
                keepAliveTime,
                timeUnit,
                workQueue,
                threadFactory);
        executor.allowCoreThreadTimeOut(allowCoreThreadTimeOut);
        executor.setRejectedExecutionHandler(resolveRejectedExecutionHandler(rejectedExecutionHandler));
        return executor;
    }

    private static RejectedExecutionHandler resolveRejectedExecutionHandler(
            RejectedExecutionHandler rejectedExecutionHandler
    ) {
        if (rejectedExecutionHandler == null) {
            return new LoggingCallerRunsPolicy(null);
        }
        if (rejectedExecutionHandler.getClass() == ThreadPoolExecutor.CallerRunsPolicy.class
                || (rejectedExecutionHandler instanceof ThreadPoolExecutor.CallerRunsPolicy
                        && rejectedExecutionHandler.getClass().getEnclosingClass() == ThreadPoolRejectedPolicy.class)) {
            return new LoggingCallerRunsPolicy(rejectedExecutionHandler);
        }
        return rejectedExecutionHandler;
    }

    private static void logFailure(Throwable failure) {
        log.error("Uncaught failure in Camel async task on thread '{}'",
                Thread.currentThread().getName(), failure);
    }

    private static final class LoggingCallerRunsPolicy extends ThreadPoolExecutor.CallerRunsPolicy {

        private final RejectedExecutionHandler delegate;

        private LoggingCallerRunsPolicy(RejectedExecutionHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
            if (!e.isShutdown()) {
                try {
                    r.run();
                } catch (Throwable t) {
                    logFailure(t);
                    throw t;
                }
            }
        }

        @Override
        public String toString() {
            return delegate != null ? delegate.toString() : super.toString();
        }
    }

    private static final class LoggingRejectableThreadPoolExecutor extends RejectableThreadPoolExecutor {

        private LoggingRejectableThreadPoolExecutor(
                int corePoolSize,
                int maximumPoolSize,
                long keepAliveTime,
                TimeUnit unit,
                BlockingQueue<Runnable> workQueue,
                ThreadFactory threadFactory
        ) {
            super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, threadFactory);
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

        @Override
        protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            if (t != null) {
                logFailure(t);
            }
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
