package org.qubership.integration.platform.runtime.catalog.consul.exception;

public class ConsulClientException extends RuntimeException {
    public ConsulClientException(String message) {
        super(message);
    }
}
