package org.qubership.integration.platform.engine.routes.driver;

import org.apache.camel.Exchange;
import org.apache.camel.support.DefaultExchange;
import org.qubership.integration.platform.engine.routes.entrypoint.execution.SnapshotExchangeCompletion;
import org.qubership.integration.platform.engine.routes.entrypoint.execution.SnapshotExchangeHeaders;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class HttpTriggerCompletions {
    private final ConcurrentLinkedQueue<Exchange> results = new ConcurrentLinkedQueue<>();
    private final CountDownLatch pending;

    HttpTriggerCompletions(int expected) {
        pending = new CountDownLatch(expected);
    }

    void servletCompleted(Exchange exchange) {
        capture(exchange, SnapshotExchangeCompletion.failure(exchange));
    }

    void bridgeCompleted(Exchange exchange) {
        capture(exchange, exchange.getException());
    }

    private void capture(Exchange exchange, Exception failure) {
        Exchange snapshot = new DefaultExchange(exchange.getContext());
        snapshot.setExchangeId(exchange.getExchangeId());
        snapshot.setException(failure);
        exchange.getAllProperties().forEach(snapshot::setProperty);
        SnapshotExchangeHeaders.capture(snapshot, exchange);
        results.add(snapshot);
        pending.countDown();
    }

    void await(String scenarioId, String invocationId, long timeoutSeconds) throws InterruptedException {
        if (!pending.await(timeoutSeconds, TimeUnit.SECONDS)) {
            throw new IllegalStateException("HTTP trigger scenario '" + scenarioId + "' invocation '" + invocationId
                    + "' timed out after " + timeoutSeconds + " seconds waiting for request completion. "
                    + "Pending requests: " + pending.getCount() + ".");
        }
    }

    Exchange first() {
        return results.peek();
    }

    int size() {
        return results.size();
    }

    int distinctExchangeIds() {
        return Math.toIntExact(results.stream().map(Exchange::getExchangeId).distinct().count());
    }

    int failedExchanges() {
        return Math.toIntExact(results.stream().filter(exchange -> exchange.getException() != null).count());
    }
}
