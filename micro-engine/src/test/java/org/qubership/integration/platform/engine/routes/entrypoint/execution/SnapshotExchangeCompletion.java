package org.qubership.integration.platform.engine.routes.entrypoint.execution;

import org.apache.camel.Exchange;

public final class SnapshotExchangeCompletion {
    private SnapshotExchangeCompletion() {
    }

    public static Exception failure(Exchange exchange) {
        Exception active = exchange.getException();
        if (active != null || exchange.getExchangeExtension().isFailureHandled()) {
            return active;
        }
        // Camel clears the active exception while it runs onCompletion processors.
        return exchange.getProperty(Exchange.EXCEPTION_CAUGHT, Exception.class);
    }
}
