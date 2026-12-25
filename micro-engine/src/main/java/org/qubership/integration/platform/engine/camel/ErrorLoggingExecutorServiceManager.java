package org.qubership.integration.platform.engine.camel;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Delegate;
import org.apache.camel.CamelContext;
import org.apache.camel.ShutdownableService;
import org.apache.camel.spi.ExecutorServiceManager;
import org.apache.camel.spi.ThreadPoolProfile;
import org.apache.camel.support.service.ServiceSupport;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/**
 * Logs failures from ordinary and cached pools, including failures held by discarded futures.
 * Camel registers and shuts down the original pools. Scheduled executors pass through unchanged.
 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class ErrorLoggingExecutorServiceManager extends ServiceSupport implements ExecutorServiceManager {
    // Camel already registered the original manager for startup. Only the current manager receives shutdown.
    @Delegate(excludes = ShutdownableService.class)
    private final ExecutorServiceManager delegate;

    public static void install(CamelContext context) {
        context.setExecutorServiceManager(new ErrorLoggingExecutorServiceManager(context.getExecutorServiceManager()));
    }

    @Override
    protected void doStop() {
        delegate.stop();
    }

    @Override
    protected void doShutdown() {
        delegate.shutdown();
    }

    @Override
    public ExecutorService newDefaultThreadPool(Object source, String name) {
        return new ErrorLoggingExecutor(delegate.newDefaultThreadPool(source, name));
    }

    @Override
    public ExecutorService newThreadPool(Object source, String name, ThreadPoolProfile profile) {
        return new ErrorLoggingExecutor(delegate.newThreadPool(source, name, profile));
    }

    @Override
    public ExecutorService newThreadPool(Object source, String name, String profileId) {
        // Camel returns null when it cannot resolve the named profile.
        return Optional.ofNullable(delegate.newThreadPool(source, name, profileId))
                .map(ErrorLoggingExecutor::new)
                .orElse(null);
    }

    @Override
    public ExecutorService newThreadPool(Object source, String name, int poolSize, int maxPoolSize) {
        return new ErrorLoggingExecutor(delegate.newThreadPool(source, name, poolSize, maxPoolSize));
    }

    @Override
    public ExecutorService newSingleThreadExecutor(Object source, String name) {
        return new ErrorLoggingExecutor(delegate.newSingleThreadExecutor(source, name));
    }

    @Override
    public ExecutorService newCachedThreadPool(Object source, String name) {
        return new ErrorLoggingExecutor(delegate.newCachedThreadPool(source, name));
    }

    @Override
    public ExecutorService newFixedThreadPool(Object source, String name, int poolSize) {
        return new ErrorLoggingExecutor(delegate.newFixedThreadPool(source, name, poolSize));
    }

    private static ExecutorService original(ExecutorService pool) {
        return pool instanceof ErrorLoggingExecutor wrapped ? wrapped.executor : pool;
    }

    @Override
    public void shutdown(ExecutorService pool) {
        delegate.shutdown(original(pool));
    }

    @Override
    public void shutdownGraceful(ExecutorService pool) {
        delegate.shutdownGraceful(original(pool));
    }

    @Override
    public void shutdownGraceful(ExecutorService pool, long timeout) {
        delegate.shutdownGraceful(original(pool), timeout);
    }

    @Override
    public List<Runnable> shutdownNow(ExecutorService pool) {
        List<Runnable> tasks = delegate.shutdownNow(original(pool));
        return pool instanceof ErrorLoggingExecutor && tasks != null ? ErrorLoggingExecutor.originalTasks(tasks) : tasks;
    }

    @Override
    public boolean awaitTermination(ExecutorService pool, long timeout) throws InterruptedException {
        return delegate.awaitTermination(original(pool), timeout);
    }
}
